#!/usr/bin/env bash
# The group's private certificate authority, and one certificate per AISafe component, for mutual
# TLS between the services and TLS to RabbitMQ (Assignment 3, WP4).
#
#   deploy/pki/make-certs.sh           make what is missing in deploy/pki/out/ (ignored by git)
#   deploy/pki/make-certs.sh --apply   also store them in the cluster as Secrets tls-<component>
#
# The CA key never leaves this computer and is never in git. Each component's certificate is valid
# for its Service names and for every replica behind its headless Service
# (<name>-0.<name>.aisafe.svc.cluster.local, ...), and can act as server and as client, which is
# what mutual TLS needs. "entry" is the entry of the system: clients see its certificate, and it shows
# it to the services. Signatures are SHA-256 with RSA.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
OUT=$HERE/out
KUBECTL=${KUBECTL:-kubectl}
NAMESPACE=aisafe
DAYS=${DAYS:-365}
COMPONENTS=(airports-routes aircraft-maintenance flight-ops login rabbitmq keycloak entry)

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

for name in "${COMPONENTS[@]}"; do
  # One made before its present names were added is made again
  if [ -f "$OUT/$name.crt" ]; then
    names=$(openssl x509 -in "$OUT/$name.crt" -noout -text)
    [[ $names == *"DNS:$name-client.$NAMESPACE"* ]] && continue
  fi
  echo "Certificate for $name"
  openssl genrsa -out "$OUT/$name.key" 2048 2> /dev/null
  openssl req -new -sha256 -key "$OUT/$name.key" -subj "/CN=$name/O=AISafe SIDIS Group 7" -out "$OUT/$name.csr"
  cat > "$OUT/$name.ext" <<EOF
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth, clientAuth
subjectAltName = @names
[names]
DNS.1 = $name
DNS.2 = $name.$NAMESPACE
DNS.3 = $name.$NAMESPACE.svc
DNS.4 = $name.$NAMESPACE.svc.cluster.local
DNS.5 = *.$name.$NAMESPACE.svc.cluster.local
DNS.6 = $name-local
DNS.7 = localhost
DNS.8 = $name-client.$NAMESPACE.svc.cluster.local
EOF
  openssl x509 -req -sha256 -days "$DAYS" -in "$OUT/$name.csr" -CA "$OUT/ca.crt" -CAkey "$OUT/ca.key" \
    -CAcreateserial -extfile "$OUT/$name.ext" -out "$OUT/$name.crt" 2> /dev/null
  openssl verify -CAfile "$OUT/ca.crt" "$OUT/$name.crt" > /dev/null
  rm -f "$OUT/$name.csr" "$OUT/$name.ext"
done

if [ "${1:-}" = "--apply" ]; then
  $KUBECTL create namespace "$NAMESPACE" --dry-run=client -o yaml | $KUBECTL apply -f -
  for name in "${COMPONENTS[@]}"; do
    # tls.crt, tls.key and ca.crt: what Spring Boot's PEM SSL bundles and RabbitMQ read
    $KUBECTL -n "$NAMESPACE" create secret generic "tls-$name" \
      --from-file=tls.crt="$OUT/$name.crt" --from-file=tls.key="$OUT/$name.key" --from-file=ca.crt="$OUT/ca.crt" \
      --dry-run=client -o yaml | $KUBECTL apply -f -
  done
fi
