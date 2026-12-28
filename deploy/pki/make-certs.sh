#!/usr/bin/env bash
# The group's private certificate authority, and one certificate per AISafe component, for mutual
# TLS between the services and TLS to RabbitMQ (Assignment 3, WP4).
#
#   deploy/pki/make-certs.sh           make what is missing in deploy/pki/out/ (ignored by git)
#
# deploy/setup.sh runs it and stores each certificate in the cluster, as the Secret tls-<component>.
#
# The CA key never leaves this computer and is never in git. Each component's certificate is valid
# for its Service names and for every replica behind its headless Service
# (<name>-0.<name>.aisafe.svc.cluster.local, ...), and can act as server and as client, which is
# what mutual TLS needs. "entry" is the entry of the system: clients see its certificate, and it shows
# it to the services. "postman" is the client of the tests, "prometheus" only a client, to
# read the metrics, and "grafana" only a server: it is open to outside, and its key opens no service. Signatures are SHA-256 with RSA.
#
# CERT_IPS="192.168.1.220 ...": the virtual IPs and the nodes, where clients reach the entry and Keycloak.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
OUT=$HERE/out
NAMESPACE=aisafe
DAYS=${DAYS:-365}
COMPONENTS=(airports-routes aircraft-maintenance flight-ops rabbitmq keycloak entry postman prometheus grafana
  postgres-airports-routes postgres-aircraft-maintenance postgres-flight-ops)

mkdir -p "$OUT"
umask 077

if [ ! -f "$OUT/ca.key" ]; then
  echo "New CA in $OUT/ca.crt"
  openssl genrsa -out "$OUT/ca.key" 4096 2> /dev/null
  cat > "$OUT/ca.ext" <<EOF
[req]
distinguished_name = dn
x509_extensions = v3_ca
prompt = no
[dn]
CN = AISafe Private CA
O = AISafe SIDIS Group 7
[v3_ca]
basicConstraints = critical, CA:TRUE, pathlen:0
keyUsage = critical, keyCertSign, cRLSign
subjectKeyIdentifier = hash
EOF
  openssl req -x509 -new -sha256 -days "$((DAYS * 2))" -key "$OUT/ca.key" -config "$OUT/ca.ext" -out "$OUT/ca.crt"
fi

# The names of a component, as in subjectAltName
names_of() {
  local host=$1.$NAMESPACE.svc.cluster.local ip
  printf 'DNS:%s,' "$1" "$1.$NAMESPACE" "$1.$NAMESPACE.svc" "$host" "*.$host" "$1-client.$NAMESPACE.svc.cluster.local"
  # The services call each other through the entry of their own node, by these names
  [ "$1" != entry ] || printf 'DNS:%s,' aircraft-maintenance-local airports-routes-local
  if [ "$1" = entry ] || [ "$1" = keycloak ] || [ "$1" = grafana ]; then
    for ip in ${CERT_IPS:-}; do printf 'IP:%s,' "$ip"; done
  fi
  printf 'DNS:localhost'
}

# Whether the certificate FILE is valid for all of NAMES (one made before a name was added is made again)
has_names() {   # has_names FILE NAMES
  local present name
  present=$(openssl x509 -in "$1" -noout -text | grep -A1 'Subject Alternative Name' | tail -1 | tr -d ' ' | sed 's/IPAddress:/IP:/g')
  while read -r name; do
    [[ ",$present," == *",$name,"* ]] || return 1
  done <<< "$(tr ',' '\n' <<< "$2")"
}

for name in "${COMPONENTS[@]}"; do
  names=$(names_of "$name")
  if [ -f "$OUT/$name.crt" ] && has_names "$OUT/$name.crt" "$names"; then continue; fi
  echo "Certificate for $name"
  openssl genrsa -out "$OUT/$name.key" 2048 2> /dev/null
  openssl req -new -sha256 -key "$OUT/$name.key" -subj "/CN=$name/O=AISafe SIDIS Group 7" -out "$OUT/$name.csr"
  case $name in
    prometheus) usage=clientAuth ;;
    grafana) usage=serverAuth ;;
    *) usage="serverAuth, clientAuth" ;;
  esac
  cat > "$OUT/$name.ext" <<EOF
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature, keyEncipherment
extendedKeyUsage = $usage
subjectAltName = $names
EOF
  openssl x509 -req -sha256 -days "$DAYS" -in "$OUT/$name.csr" -CA "$OUT/ca.crt" -CAkey "$OUT/ca.key" \
    -CAcreateserial -extfile "$OUT/$name.ext" -out "$OUT/$name.crt" 2> /dev/null
  openssl verify -CAfile "$OUT/ca.crt" "$OUT/$name.crt" > /dev/null
  rm -f "${OUT:?}/${name:?}.csr" "${OUT:?}/${name:?}.ext"
done
