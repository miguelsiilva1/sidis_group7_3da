#!/usr/bin/env bash
# The TLS checks and the Postman collections, run by newman (Node.js) against the cluster of
# deploy/setup.sh, from a computer that reaches the virtual IPs. Without arguments runs everything; or
# name what to run:
#
#   CONFIG=deploy/config.laptop.sh deploy/test.sh a3-security events
#
# The passwords are read from the Secrets of the cluster.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
POSTMAN=$DEPLOY_DIR/../docs/postman
NODE=${NODE_IPS[0]}

secret() { kube -n aisafe get secret "$1" -o "jsonpath={.data.$2}" < /dev/null | base64 -d; }

# curl runs in a pod with the entry's certificate: nothing outside the cluster reaches the services
check_tls() {
  local status=0
  trap 'kube -n aisafe delete pod tls-check --ignore-not-found --wait=false < /dev/null > /dev/null' EXIT
  kube apply -f - > /dev/null <<'EOF'
apiVersion: v1
kind: Pod
metadata: { name: tls-check, namespace: aisafe }
spec:
  terminationGracePeriodSeconds: 0
  containers:
    - name: curl
      image: nginx:1.29-alpine
      command: [sleep, "600"]
      volumeMounts: [{ name: tls, mountPath: /tls, readOnly: true }]
  volumes:
    - { name: tls, secret: { secretName: tls-entry } }
EOF
  kube -n aisafe wait --for=condition=Ready pod/tls-check --timeout=120s < /dev/null > /dev/null
  # shellcheck source=compose/check-tls.sh
  (source "$DEPLOY_DIR/compose/check-tls.sh" kube -n aisafe exec -i tls-check --) || status=1
  return "$status"
}

save_entry_cert
failed=()
[ $# -gt 0 ] || set -- tls a3-security distributed a2 events
for name in "$@"; do
  echo "== $name"
  if [ "$name" = tls ]; then
    check_tls || failed+=("$name")
    continue
  fi
  args=()
  for replica in 0 1 2; do args+=(--env-var "ar_$replica=http://$NODE:3082$replica"); done
  npx --yes newman@6 run "$POSTMAN/aisafe-$name.postman_collection.json" \
    -e "$POSTMAN/aisafe-local.postman_environment.json" "${args[@]}" \
    --ssl-extra-ca-certs "$ENTRY_CERT" --reporters cli --reporter-cli-no-console \
    --env-var "node=$NODE" --env-var "auth=https://$VIP_LOGIN" \
    --env-var "am_vip=$VIP_AIRCRAFT_MAINTENANCE" --env-var "ar_vip=$VIP_AIRPORTS_ROUTES" --env-var "fo_vip=$VIP_FLIGHT_OPS" \
    --env-var "rabbit_vip=$VIP_RABBITMQ" --env-var "rabbit_api=https://$VIP_RABBITMQ/api" \
    --env-var "users_password=$(secret keycloak-realm users-password)" \
    --env-var "admin_password=$(secret keycloak-realm admin-user-password)" \
    --env-var "flight_ops_client_secret=$(secret keycloak-realm flight-ops)" \
    --env-var "postman_password=$(secret aisafe-rabbitmq postman-password)" \
    --env-var "rabbit_password=$(secret aisafe-rabbitmq admin-password)" < /dev/null || failed+=("$name")
done
[ ${#failed[@]} -eq 0 ] || { echo "Failed: ${failed[*]}" >&2; exit 1; }
