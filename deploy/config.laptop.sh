# shellcheck shell=bash
# AISafe on one computer: a k3s cluster of a single node, inside a Docker container. Nothing here is
# personal, so there is nothing to copy or adjust:
#   CONFIG=deploy/config.laptop.sh deploy/setup.sh
# See config.example.sh for what each value means.
MACHINES=docker
K3S_CONTAINER=aisafe-k3s
NODES=("k3s localhost")

K3S_VERSION=v1.36.5+k3s1

# In the place of the virtual IPs: ports of this computer, the same as in deploy/compose
VIP_AIRCRAFT_MAINTENANCE=localhost:10441
VIP_AIRPORTS_ROUTES=localhost:10442
VIP_FLIGHT_OPS=localhost:10443
VIP_LOGIN=localhost:10445
VIP_RABBITMQ=localhost:10446

# The services, compiled here with the Dockerfile (does not need Java)
IMAGES=local
