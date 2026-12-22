#!/usr/bin/env bash
# One value of a Secret of the cluster, for example the password of the test users:
#   deploy/secret.sh keycloak-realm users-password
#   NAMESPACE=observability deploy/secret.sh grafana admin-password
set -euo pipefail
source "$(dirname "$0")/lib.sh"
kube -n "${NAMESPACE:-aisafe}" get secret "${1:?usage: $0 SECRET KEY}" -o "jsonpath={.data.${2:?usage: $0 SECRET KEY}}" < /dev/null | base64 -d
