#!/usr/bin/env bash
# Checks, against the local environment, that the services and RabbitMQ refuse connections without a
# certificate of the group's CA, and accept those with one. The services are not reachable from this
# computer without the entry, so curl runs in its container.
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
inside() { docker compose --env-file "$HERE/.run/secrets.env" -f "$HERE/compose.yaml" exec -T entry "$@"; }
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

# From this computer: "yes" when RabbitMQ answers AMQP (its Connection.Start names the product)
amqp() {
  { printf 'AMQP\000\000\011\001'; sleep 2; } | openssl s_client -quiet -connect localhost:5671 \
    -CAfile "$HERE/.run/tls/entry/ca.crt" "$@" 2> /dev/null | grep -aq RabbitMQ && echo yes || echo no
}
ours=(-cert "$HERE/.run/tls/entry/tls.crt" -key "$HERE/.run/tls/entry/tls.key")
check "RabbitMQ answers without a certificate" no "$(amqp)"
check "RabbitMQ answers with a certificate of another CA" no "$(amqp -cert "$other/crt" -key "$other/key")"
check "RabbitMQ answers with a certificate of our CA" yes "$(amqp "${ours[@]}")"
inside nc -z -w 2 rabbitmq-client.aisafe.svc.cluster.local 5672 && open=open || open=closed
check "RabbitMQ without TLS (port 5672)" closed "$open"

[ "$failures" -eq 0 ]
