# 0006 - Mutual TLS in the services, with a private CA made by a script

**Status:** Accepted (WP4); the cluster's manifests still have to turn it on

## Context
Assignment 3 asks for mutual TLS between internal services, with certificates of a private CA, and TLS to
the broker.

## Decision
- TLS is done by each service (Spring SSL bundle `aisafe`, profile `tls`), for its server, its HTTP
  clients (`InternalHttp`) and RabbitMQ. One certificate per service, shared by its replicas, valid for
  `*.<service>.aisafe.svc.cluster.local`.
- `make-certs.sh` (openssl) is the CA. Its key stays on the computer of who installs.
- The entry has a certificate too, so the services have a single port, always with mutual TLS.
- Health has a port of its own in plain HTTP: the kubelet has no certificate.
- RabbitMQ asks for a certificate, and the services still log in with user and password, because the
  permissions are per user.

## Alternatives
- Service mesh (Linkerd, Istio): mutual TLS and rotation without code, but one more proxy per pod and a
  control plane, too much for a laptop.
- cert-manager: renews certificates by itself; one more component to install. A good next step.
- One certificate for everything: simpler, but no service could be told from another.

## Consequences
- Certificates last 365 days and are not renewed by themselves: delete them from `deploy/pki/out`, run
  the script and restart the services.
- There is no revocation: a stolen key means a new CA.
- Being "a certificate of the group" opens the connection; what the caller may do is decided by its token.
