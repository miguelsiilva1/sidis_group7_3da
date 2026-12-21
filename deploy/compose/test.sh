#!/usr/bin/env bash
# The Postman collections, run by newman (Node.js) against the local environment started by up.sh, and
# the TLS checks. Without arguments runs everything; or name the collections:
#
#   deploy/compose/test.sh a3-security events
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
POSTMAN=$HERE/../../docs/postman
# shellcheck source=/dev/null
source "$HERE/.run/secrets.env"

failed=()
[ $# -gt 0 ] || set -- tls a3-security distributed a2 events
for name in "$@"; do
  echo "== $name"
  if [ "$name" = tls ]; then
    "$HERE/check-tls.sh" || failed+=("$name")
    continue
  fi
  npx --yes newman@6 run "$POSTMAN/aisafe-$name.postman_collection.json" \
    -e "$POSTMAN/aisafe-local.postman_environment.json" \
    --ssl-extra-ca-certs "$HERE/../pki/out/ca.crt" --reporters cli --reporter-cli-no-console \
    --env-var "users_password=$AISAFE_USERS_PASSWORD" --env-var "admin_password=$AISAFE_ADMIN_PASSWORD" \
    --env-var "flight_ops_client_secret=$FLIGHT_OPS_CLIENT_SECRET" \
    --env-var "postman_password=$RABBITMQ_POSTMAN_PASSWORD" --env-var "rabbit_password=$RABBITMQ_ADMIN_PASSWORD" \
    || failed+=("$name")
done
[ ${#failed[@]} -eq 0 ] || { echo "Failed: ${failed[*]}" >&2; exit 1; }
