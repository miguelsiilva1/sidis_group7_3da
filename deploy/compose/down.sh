#!/usr/bin/env bash
# Stops the local environment and deletes its containers, their data and network. Certificates and secrets stay in .run/.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
docker compose --env-file "$HERE/.run/secrets.env" -f "$HERE/compose.yaml" down -v
