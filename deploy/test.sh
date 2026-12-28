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
source "$DEPLOY_DIR/newman.sh"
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
  (REPLICA_HOST=$NODE; source "$DEPLOY_DIR/compose/check-tls.sh" kube -n aisafe exec -i tls-check --) || status=1
  return "$status"
}

save_entry_cert
failed=()
[ $# -gt 0 ] || set -- tls a3-security a3-saga distributed a2 events
for name in "$@"; do
  echo "== $name"
  if [ "$name" = tls ]; then
    check_tls || failed+=("$name")
    continue
  fi
  run_collection "$name" <<EOF || failed+=("$name")
node=$NODE
ar_0=https://$NODE:30820
ar_1=https://$NODE:30821
ar_2=https://$NODE:30822
auth=https://$VIP_LOGIN
am_vip=$VIP_AIRCRAFT_MAINTENANCE
ar_vip=$VIP_AIRPORTS_ROUTES
fo_vip=$VIP_FLIGHT_OPS
rabbit_vip=$VIP_RABBITMQ
rabbit_api=https://$VIP_RABBITMQ/api
users_password=$(secret keycloak-realm users-password)
admin_password=$(secret keycloak-realm admin-user-password)
flight_ops_client_secret=$(secret keycloak-realm flight-ops)
postman_password=$(secret aisafe-rabbitmq postman-password)
rabbit_password=$(secret aisafe-rabbitmq admin-password)
EOF
done
[ ${#failed[@]} -eq 0 ] || { echo "Failed: ${failed[*]}" >&2; exit 1; }
