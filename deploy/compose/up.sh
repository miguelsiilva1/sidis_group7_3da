#!/usr/bin/env bash
# AISafe on this computer (compose.yaml): makes what is missing (certificates, secrets, images) and
# starts it. Needs Docker with about 5 GB of memory, and openssl.
#
#   deploy/compose/up.sh            build the images and start
#   deploy/compose/up.sh --no-build start with the images already built
#   deploy/compose/down.sh          stop and delete the containers
#
# The secrets are random and stay in deploy/compose/.run/ (ignored by git).
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
RUN=$HERE/.run
SERVICES=(aircraft-maintenance airports-routes flight-ops)
compose() { docker compose --env-file "$RUN/secrets.env" -f "$HERE/compose.yaml" "$@"; }
random() { openssl rand -hex 16; }

# Only the owner enters .run; inside it the files are readable, for the users of the containers
mkdir -p "$RUN" && chmod 700 "$RUN"

if [ ! -f "$RUN/secrets.env" ]; then
  echo "KEYCLOAK_ADMIN_USERNAME=kcadmin" > "$RUN/secrets.env"
fi
for name in KEYCLOAK_ADMIN_PASSWORD AISAFE_ADMIN_PASSWORD AISAFE_USERS_PASSWORD \
    AIRPORTS_ROUTES_CLIENT_SECRET AIRCRAFT_MAINTENANCE_CLIENT_SECRET FLIGHT_OPS_CLIENT_SECRET \
    RABBITMQ_ADMIN_PASSWORD RABBITMQ_AIRCRAFT_MAINTENANCE_PASSWORD RABBITMQ_AIRPORTS_ROUTES_PASSWORD \
    RABBITMQ_FLIGHT_OPS_PASSWORD RABBITMQ_POSTMAN_PASSWORD \
    POSTGRES_AIRCRAFT_MAINTENANCE_PASSWORD POSTGRES_AIRPORTS_ROUTES_PASSWORD POSTGRES_FLIGHT_OPS_PASSWORD; do
  grep -q "^${name}=" "$RUN/secrets.env" || echo "$name=$(random)" >> "$RUN/secrets.env"
done
# shellcheck source=/dev/null
source "$RUN/secrets.env"

PKI=$HERE/../pki/out
"$HERE/../pki/make-certs.sh"
for name in "${SERVICES[@]}" "${SERVICES[@]/#/postgres-}" rabbitmq keycloak entry; do
  mkdir -p "$RUN/tls/$name"
  install -m 644 "$HERE/../pki/out/$name.crt" "$RUN/tls/$name/tls.crt"
  install -m 644 "$HERE/../pki/out/$name.key" "$RUN/tls/$name/tls.key"
  install -m 644 "$HERE/../pki/out/ca.crt" "$RUN/tls/$name/ca.crt"
  chmod 755 "$RUN/tls" "$RUN/tls/$name"
done

if [ "${1:-}" != --no-build ]; then
  compose build aircraft-maintenance-0 airports-routes-0 flight-ops-0
fi

# Always a new environment: the replicas keep their data in memory (H2), so the shared PostgreSQL
# stores of a previous run would outlive it, and flight ids would be given again to new flights
# while the aircraft's stream still holds the decisions on the old ones
if [ -n "$(compose ps -aq)" ]; then
  echo "Removing the previous environment"
  compose down -v > /dev/null
fi
compose up -d keycloak rabbitmq postgres-aircraft-maintenance postgres-airports-routes postgres-flight-ops
echo "Waiting for RabbitMQ and Keycloak"
# As the user rabbitmq: as root, a first call before the broker is up would create its cookie as root
ctl() { compose exec -T -u rabbitmq rabbitmq rabbitmqctl -q "$@"; }
for _ in $(seq 60); do ctl await_startup > /dev/null 2>&1 && break; sleep 2; done
for _ in $(seq 60); do
  curl -sf --cacert "$HERE/../pki/out/ca.crt" -o /dev/null https://localhost:10445/realms/aisafe && break
  sleep 2
done

# One RabbitMQ user per service, which may only touch its own exchange and queues, the shared ones, and
# the events of the services it reads: the same permissions as in the cluster (setup.sh)
# The password goes by the input: in the command, others on this computer could see it
add_user() { compose exec -T -u rabbitmq rabbitmq sh -c 'read -r password; rabbitmqctl -q add_user "$1" "$password"' sh "$1" <<< "$2" > /dev/null; }
user() {   # user NAME PASSWORD EXCHANGES-IT-READS
  local own="$1\\..*|aisafe\\.commands|aisafe\\.dead-letter" reads=""
  ctl list_users --no-table-headers | cut -f1 | grep -qx "$1" || add_user "$1" "$2"
  [ -z "$3" ] || reads="|($3)\\.events"
  ctl set_permissions -p / "$1" "^($own$reads)\$" "^($own|amq\\.default)\$" "^($own$reads|amq\\.rabbitmq\\.reply-to.*)\$"
}
user aircraft-maintenance "$RABBITMQ_AIRCRAFT_MAINTENANCE_PASSWORD" ""
user airports-routes "$RABBITMQ_AIRPORTS_ROUTES_PASSWORD" "aircraft-maintenance"
user flight-ops "$RABBITMQ_FLIGHT_OPS_PASSWORD" "aircraft-maintenance|airports-routes"
ctl list_users --no-table-headers | cut -f1 | grep -qx postman || add_user postman "$RABBITMQ_POSTMAN_PASSWORD"
ctl set_permissions -p / postman '^postman\..*$' '^postman\..*$' '^(postman\..*|.*\.events)$'
ctl set_user_tags postman management

compose up -d
echo "Waiting for the services"
for port in 30810 30811 30812 30820 30821 30822 30830 30831 30832; do
  ready=no
  for _ in $(seq 90); do
    curl -sf --cacert "$PKI/ca.crt" --cert "$PKI/postman.crt" --key "$PKI/postman.key" \
      -o /dev/null "https://localhost:$port/actuator/health/readiness" && ready=yes && break
    sleep 2
  done
  [ "$ready" = yes ] || { echo "The replica on port $port is not ready: see docker compose -p aisafe-a3 logs" >&2; exit 1; }
done
echo "AISafe is up. Tests: deploy/compose/test.sh"
