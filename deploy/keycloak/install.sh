#!/usr/bin/env bash
# Installs Keycloak and the "aisafe" realm in the cluster that kubectl points at (namespace aisafe).
#
#   deploy/keycloak/install.sh https://auth.aisafe.local
#
# The argument is the address clients use to reach Keycloak: it becomes the issuer of the tokens
# and must match security.oauth2.issuer-uri of the services (followed by /realms/aisafe).
#
# On the first run it makes random passwords and client secrets (the user admin has its own password,
# apart from the test users') and keeps them in
# deploy/keycloak/.secrets.env (ignored by git) and in the Secret keycloak-realm. Later runs reuse
# them, so tokens and Postman environments keep working. Nothing secret is ever written to git.
set -euo pipefail

KUBECTL=${KUBECTL:-kubectl}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
SECRETS=$HERE/.secrets.env
HOSTNAME_URL=${1:?usage: $0 <public Keycloak URL, e.g. https://auth.aisafe.local>}

random() { head -c 24 /dev/urandom | base64 | tr -d '/+=' ; }

if [ ! -f "$SECRETS" ]; then
  umask 077
  cat > "$SECRETS" <<EOF
KEYCLOAK_ADMIN_USERNAME=kcadmin
KEYCLOAK_ADMIN_PASSWORD=$(random)
AISAFE_ADMIN_PASSWORD=$(random)
AISAFE_USERS_PASSWORD=$(random)
AIRPORTS_ROUTES_CLIENT_SECRET=$(random)
AIRCRAFT_MAINTENANCE_CLIENT_SECRET=$(random)
FLIGHT_OPS_CLIENT_SECRET=$(random)
EOF
  echo "New secrets in $SECRETS (keep it; it is not in git)."
fi
# An install made before the admin user had its own password: give it one
grep -q '^AISAFE_ADMIN_PASSWORD=' "$SECRETS" || echo "AISAFE_ADMIN_PASSWORD=$(random)" >> "$SECRETS"
# shellcheck source=/dev/null
source "$SECRETS"

$KUBECTL create namespace aisafe --dry-run=client -o yaml | $KUBECTL apply -f -

$KUBECTL -n aisafe create secret generic keycloak-realm \
  --from-literal=admin-username="$KEYCLOAK_ADMIN_USERNAME" \
  --from-literal=admin-password="$KEYCLOAK_ADMIN_PASSWORD" \
  --from-literal=admin-user-password="$AISAFE_ADMIN_PASSWORD" \
  --from-literal=users-password="$AISAFE_USERS_PASSWORD" \
  --from-literal=airports-routes="$AIRPORTS_ROUTES_CLIENT_SECRET" \
  --from-literal=aircraft-maintenance="$AIRCRAFT_MAINTENANCE_CLIENT_SECRET" \
  --from-literal=flight-ops="$FLIGHT_OPS_CLIENT_SECRET" \
  --dry-run=client -o yaml | $KUBECTL apply -f -

$KUBECTL -n aisafe create configmap keycloak-config --from-literal=hostname="$HOSTNAME_URL" \
  --dry-run=client -o yaml | $KUBECTL apply -f -
$KUBECTL -n aisafe create configmap keycloak-realm --from-file=realm-aisafe.json="$HERE/realm-aisafe.json" \
  --dry-run=client -o yaml | $KUBECTL apply -f -

$KUBECTL apply -f "$HERE/keycloak.yaml"
$KUBECTL -n aisafe rollout status deployment/keycloak --timeout=300s

cat <<EOF

Keycloak is ready. Issuer of the tokens: $HOSTNAME_URL/realms/aisafe
A token for a test user (password AISAFE_USERS_PASSWORD in $SECRETS):
  curl -s -d grant_type=password -d client_id=aisafe-cli -d username=planner \\
       --data-urlencode "password=\$AISAFE_USERS_PASSWORD" \\
       $HOSTNAME_URL/realms/aisafe/protocol/openid-connect/token
EOF
