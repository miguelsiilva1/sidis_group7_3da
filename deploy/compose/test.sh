#!/usr/bin/env bash
# The Postman collections, run by newman (Node.js) against the local environment started by up.sh, and
# the TLS checks. Without arguments runs everything; or name the collections:
#
#   deploy/compose/test.sh a3-security events
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
source "$HERE/../newman.sh"
# shellcheck source=/dev/null
source "$HERE/.run/secrets.env"

failed=()
[ $# -gt 0 ] || set -- tls a3-security a3-saga distributed a2 events
for name in "$@"; do
  echo "== $name"
  if [ "$name" = tls ]; then
    "$HERE/check-tls.sh" || failed+=("$name")
    continue
  fi
  run_collection "$name" <<EOF || failed+=("$name")
users_password=$AISAFE_USERS_PASSWORD
admin_password=$AISAFE_ADMIN_PASSWORD
flight_ops_client_secret=$FLIGHT_OPS_CLIENT_SECRET
postman_password=$RABBITMQ_POSTMAN_PASSWORD
rabbit_password=$RABBITMQ_ADMIN_PASSWORD
EOF
done
[ ${#failed[@]} -eq 0 ] || { echo "Failed: ${failed[*]}" >&2; exit 1; }
