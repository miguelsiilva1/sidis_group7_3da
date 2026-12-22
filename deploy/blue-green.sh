#!/usr/bin/env bash
# Blue-Green deployment of flight-ops (variant D1), on the cluster of deploy/setup.sh. Blue is the set of
# replicas of setup.sh (flight-ops-0..2); Green is a second set with the new version (flight-ops-green-3..5),
# which exists only during the deployment. Both keep the same data (MirrorSync), so either can serve.
#
#   deploy/blue-green.sh start [IMAGE]   makes Green with IMAGE (default: the one Blue runs); clients stay on Blue
#   deploy/blue-green.sh switch          sends the clients to Green
#   deploy/blue-green.sh rollback        sends the clients back to Blue; Green stays, to look at what went wrong
#   deploy/blue-green.sh finish          the new version stays: Blue gets it too, takes the clients back, Green goes
#   deploy/blue-green.sh remove          the new version does not stay: removes Green (after a rollback)
#   deploy/blue-green.sh status
#
# Needs python3, besides what setup.sh needs.
set -euo pipefail
source "$(dirname "$0")/lib.sh"

k() { kube -n aisafe "$@" < /dev/null; }
live() { k get service flight-ops-live -o 'jsonpath={.spec.selector.color}'; }
green_exists() { k get statefulset flight-ops-green > /dev/null 2>&1; }
need_green() { green_exists || { echo "There is no Green: deploy/blue-green.sh start" >&2; exit 1; }; }

# Two rounds of MirrorSync (3 s each) and the requests still being answered by the colour that is left
SETTLE_SECONDS=10

send_clients_to() {   # send_clients_to COLOUR
  local ready
  ready=$(k get pods -l "app=flight-ops,color=$1" -o 'jsonpath={range .items[*]}{.status.containerStatuses[0].ready}{"\n"}{end}' | grep -c true) || true
  [ "$ready" = 3 ] || { echo "Only $ready of the 3 replicas of $1 are ready: the clients stay on $(live)." >&2; return 1; }
  k patch service flight-ops-live -p "{\"spec\":{\"selector\":{\"app\":\"flight-ops\",\"color\":\"$1\"}}}" > /dev/null
  echo "Clients on $1"
}

start() {
  ! green_exists || { echo "Green already exists: finish or remove it first." >&2; exit 1; }
  log "Green: a second set of replicas, with ${1:-the image of Blue}"
  # Blue's own definition, with other names, the other colour and the two rings swapped. The numbers start
  # at 3 because each replica numbers its flights from its own number.
  k get statefulset flight-ops -o json | IMAGE=${1:-} python3 -c '
import json, os, sys
s = json.load(sys.stdin)
spec, pod = s["spec"], s["spec"]["template"]
app = pod["spec"]["containers"][0]
env = {e["name"]: e for e in app["env"]}
env["PEERS"]["value"], env["MIRROR_PEERS"]["value"] = env["MIRROR_PEERS"]["value"], env["PEERS"]["value"]
app["image"] = os.environ["IMAGE"] or app["image"]
spec["selector"]["matchLabels"]["color"] = pod["metadata"]["labels"]["color"] = "green"
spec["ordinals"] = {"start": 3}
claims = [{"metadata": {"name": c["metadata"]["name"]}, "spec": c["spec"]} for c in spec["volumeClaimTemplates"]]
spec["volumeClaimTemplates"] = claims
json.dump({"apiVersion": "apps/v1", "kind": "StatefulSet",
           "metadata": {"name": "flight-ops-green", "namespace": "aisafe"}, "spec": spec}, sys.stdout)' \
    | kube apply -f - > /dev/null
  k rollout status statefulset/flight-ops-green --timeout=600s
}

remove_green() {
  [ "$(live)" = blue ] || { echo "The clients are on Green: rollback or finish first." >&2; return 1; }
  sleep "$SETTLE_SECONDS"   # Blue takes the last changes of Green
  k delete statefulset flight-ops-green --wait > /dev/null
  k wait --for=delete pod -l app=flight-ops,color=green --timeout=120s > /dev/null
  k delete pvc data-flight-ops-green-3 data-flight-ops-green-4 data-flight-ops-green-5 > /dev/null
  echo "Green removed"
}

finish() {
  local image
  [ "$(live)" = green ] || { echo "The clients are not on Green: switch first." >&2; return 1; }
  image=$(k get statefulset flight-ops-green -o 'jsonpath={.spec.template.spec.containers[0].image}')
  log "Blue gets $image, without clients"
  k set image statefulset/flight-ops "app=$image" > /dev/null
  k rollout status statefulset/flight-ops --timeout=600s
  sleep "$SETTLE_SECONDS"
  send_clients_to blue
  remove_green
}

case ${1:-status} in
  start) start "${2:-}" ;;
  switch) need_green; send_clients_to green ;;
  rollback) need_green; send_clients_to blue ;;
  finish) need_green; finish ;;
  remove) need_green; remove_green ;;
  status)
    echo "Clients on $(live)"
    k get pods -l app=flight-ops -L color -o 'custom-columns=REPLICA:.metadata.name,COLOUR:.metadata.labels.color,READY:.status.containerStatuses[0].ready,IMAGE:.spec.containers[0].image' ;;
  *) sed -n '2,14p' "$0" | cut -c3-; exit 1 ;;
esac
