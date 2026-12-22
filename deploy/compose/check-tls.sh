#!/usr/bin/env bash
# Checks that the services and RabbitMQ refuse connections without a certificate
# of the group's CA, or without TLS, and accept those with one. They are not reachable from this computer
# without the entry, so curl runs inside: in the entry's container (deploy/compose), or where the
# arguments say (deploy/test.sh: a pod of the cluster).
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
[ $# -gt 0 ] || set -- docker compose --env-file "$HERE/.run/secrets.env" -f "$HERE/compose.yaml" exec -T entry
INSIDE=("$@")
inside() { "${INSIDE[@]}" "$@"; }
failures=0
check() {   # check DESCRIPTION EXPECTED ACTUAL
  if [ "$2" = "$3" ]; then echo "  ok    $1"; else echo "  FAIL  $1 (expected $2, got $3)"; failures=$((failures + 1)); fi
}
# The HTTP status, or "refused" when there was no HTTP answer at all
status() { inside curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$@" 2> /dev/null | sed 's/^000$/refused/'; }

mine=(--cert /tls/tls.crt --key /tls/tls.key --cacert /tls/ca.crt)
# A certificate with the right name, but signed by nobody the services know
other=$(mktemp -d); trap 'rm -rf "$other"' EXIT
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=flight-ops -keyout "$other/key" -out "$other/crt" 2> /dev/null
cat "$other/key" "$other/crt" | inside sh -c 'cat > /tmp/other.pem'

for target in aircraft-maintenance:8081 airports-routes:8082 flight-ops:8083; do
  service=${target%:*}
  url=https://$service-0.$service.aisafe.svc.cluster.local:${target#*:}/api/x
  check "$service without a certificate" refused "$(status --cacert /tls/ca.crt "$url")"
  check "$service with a certificate of another CA" refused "$(status --cacert /tls/ca.crt --cert /tmp/other.pem "$url")"
  check "$service in plain HTTP" 400 "$(status "${url/https/http}")"
  check "$service with a certificate of our CA, no token" 403 "$(status "${mine[@]}" "$url")"
done

# From this computer: the port of one replica, which goes through the entry
PKI=$HERE/../pki/out
port() { curl -s -o /dev/null -w '%{http_code}' --max-time 5 --cacert "$PKI/ca.crt" "$@" 2> /dev/null | sed 's/^[04]00$/refused/'; }
replica=${REPLICA_HOST:-localhost}:30820/readyz
check "the port of a replica without a certificate" refused "$(port "https://$replica")"
check "the port of a replica with a certificate of another CA" refused "$(port --cert "$other/crt" --key "$other/key" "https://$replica")"
check "the port of a replica in plain HTTP" refused "$(port "http://$replica")"
check "the port of a replica with a certificate of our CA" 200 "$(port --cert "$PKI/postman.crt" --key "$PKI/postman.key" "https://$replica")"

# "yes" when RabbitMQ answers AMQP: to anything else than AMQP, it says its version ("AMQP 0091") and closes
amqp() {
  inside curl -s --http0.9 --max-time 5 --cacert /tls/ca.crt "$@" https://rabbitmq-client.aisafe.svc.cluster.local:5671 2> /dev/null \
    | grep -aq AMQP && echo yes || echo no
}
check "RabbitMQ answers without a certificate" no "$(amqp)"
check "RabbitMQ answers with a certificate of another CA" no "$(amqp --cert /tmp/other.pem)"
check "RabbitMQ answers with a certificate of our CA" yes "$(amqp "${mine[@]}")"
inside nc -z -w 2 rabbitmq-client.aisafe.svc.cluster.local 5672 2> /dev/null && open=open || open=closed
check "RabbitMQ without TLS (port 5672)" closed "$open"

[ "$failures" -eq 0 ]
