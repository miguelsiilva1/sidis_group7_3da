#!/usr/bin/env bash
# Builds a whole AISafe environment as described in deploy/config.sh, or brings an existing one up
# to date: it can be run as many times as needed, and changes only what changed.
# Runs on any computer with bash, ssh, curl, git and openssl: Linux, macOS, or Windows with WSL.
# On one computer alone, with only Docker (about 7 GB of memory for it):
#   CONFIG=deploy/config.laptop.sh deploy/setup.sh
#   deploy/setup.sh               # everything, in this order:
#   deploy/setup.sh machines      #   the VMs on Proxmox (nothing with MACHINES=existing)
#   deploy/setup.sh cluster       #   k3s on every node, with MetalLB
#   deploy/setup.sh app           #   Keycloak, RabbitMQ, PostgreSQL, the services and the entries (after a code change)
#   deploy/setup.sh vigia         #   the watcher of the machines
#   deploy/setup.sh check         #   waits until everything is normal and tries a few requests
# Several stages can be given: deploy/setup.sh app check
# Only when asked for, as it needs about 1 GB more of memory:
#   deploy/setup.sh observability #   Prometheus with the alerts, Grafana, Loki and Jaeger (after app)
# Only when asked for, as it adds 1 to 4 replicas (about 400 MB each):
#   deploy/setup.sh autoscaling   #   query replicas of airports-routes, as many as their CPU asks for (HPA; after app)
set -euo pipefail
source "$(dirname "$0")/lib.sh"
REPO_DIR=$(cd "$DEPLOY_DIR/.." && pwd)

# Short fingerprint of stdin, to restart pods when their configuration changes.
hash16() {
  if command -v sha256sum > /dev/null; then sha256sum; else shasum -a 256; fi | cut -c1-16
}

# A Secret as YAML, written here so that its values never appear on a command line of a node.
secret_yaml() {   # secret_yaml NAMESPACE NAME KEY=VALUE...
  printf 'apiVersion: v1\nkind: Secret\nmetadata:\n  name: %s\n  namespace: %s\ndata:\n' "$2" "$1"
  shift 2
  local kv
  for kv in "$@"; do
    printf '  %s: %s\n' "${kv%%=*}" "$(printf '%s' "${kv#*=}" | base64 | tr -d '\n')"
  done
}

# --- machines ---------------------------------------------------------------------------------

on_proxmox() {   # on_proxmox SCRIPT: runs the script on Proxmox, after this configuration
  cat "$CONFIG" "$1" | "${SSH[@]}" "$PROXMOX" "bash -euo pipefail -s"
}

wait_ssh() {   # wait_ssh IP
  for _ in $(seq 90); do
    on_node "$1" true < /dev/null 2> /dev/null && return
    sleep 2
  done
  echo "Node $1 does not answer by SSH after 3 minutes." >&2
  return 1
}

# Waits for a new VM to answer by SSH, starting it again if it stops (the vigia that would do it
# runs in the cluster, which does not exist yet). Seen once: QEMU itself crashed seconds after
# starting a new VM.
wait_vm() {   # wait_vm IP ID
  for _ in $(seq 18); do
    "${SSH[@]}" "$PROXMOX" "qm status $2 | grep -q running || { echo 'VM $2 stopped: starting it again' >&2; qm start $2; }" > /dev/null
    for _ in $(seq 5); do
      on_node "$1" true < /dev/null 2> /dev/null && return
      sleep 2
    done
  done
  echo "Node $1 (VM $2) does not answer by SSH after 3 minutes." >&2
  return 1
}

wait_node_ready() {   # wait_node_ready NAME
  for _ in $(seq 120); do
    [ "$(kube get node "$1" -o 'jsonpath={.status.conditions[?(@.type=="Ready")].status}' 2> /dev/null)" = True ] && return
    sleep 2
  done
  echo "Node $1 is not ready in k3s." >&2
  return 1
}

# A single k3s node in a container (MACHINES=docker). The clients' ports of this computer lead to the
# node ports of the services (aisafe.yaml, rabbitmq.yaml, keycloak.yaml); 6443, for the demo dashboard.
docker_node() {
  if ! docker container inspect "$K3S_CONTAINER" > /dev/null 2>&1; then
    log "k3s $K3S_VERSION in the container $K3S_CONTAINER"
    docker run -d --name "$K3S_CONTAINER" --hostname "${NODE_NAMES[0]}" --privileged --restart unless-stopped \
      --tmpfs /run --tmpfs /var/run -v "$K3S_CONTAINER:/var/lib/rancher/k3s" \
      -p 127.0.0.1:6443:6443 -p 127.0.0.1:10441-10443:30441-30443 -p 127.0.0.1:10445-10447:30445-30447 \
      -p 127.0.0.1:30810-30812:30810-30812 -p 127.0.0.1:30820-30822:30820-30822 -p 127.0.0.1:30830-30832:30830-30832 \
      "rancher/k3s:${K3S_VERSION/+/-}" server --node-name "${NODE_NAMES[0]}" --disable servicelb,traefik > /dev/null
  else
    docker start "$K3S_CONTAINER" > /dev/null
  fi
  wait_node_ready "${NODE_NAMES[0]}"
}

stage_machines() {
  if [ "$MACHINES" = docker ]; then docker_node; return; fi
  [ "$MACHINES" = proxmox ] || { log "Machines: already exist (MACHINES=$MACHINES)"; return; }
  log "Machines: VMs ${VM_IDS[*]} on Proxmox ($PROXMOX)"
  local reboots id i
  # A VM created now has a new SSH identity
  for i in "${!NODE_IPS[@]}"; do
    "${SSH[@]}" "$PROXMOX" "qm status ${VM_IDS[$i]}" &> /dev/null || ssh-keygen -q -R "${NODE_IPS[$i]}" -f "$KNOWN_HOSTS" &> /dev/null || true
  done
  reboots=$(on_proxmox "$DEPLOY_DIR/proxmox/create-vms.sh")
  for i in "${!NODE_IPS[@]}"; do wait_vm "${NODE_IPS[$i]}" "${VM_IDS[$i]}"; done
  # Changes that only apply when a VM starts again (e.g. its memory): one VM at a time, each
  # back in the cluster before the next.
  # The list is read in full first: the SSH commands below would otherwise read the rest of it.
  local to_restart=()
  read -r -a to_restart <<< "$(awk '$1 == "reboot" { print $2 }' <<< "$reboots" | tr '\n' ' ')"
  for id in ${to_restart[@]+"${to_restart[@]}"}; do
    for i in "${!VM_IDS[@]}"; do
      [ "${VM_IDS[$i]}" = "$id" ] || continue
      log "Restarting ${NODE_NAMES[$i]} ($id) to apply its new settings"
      "${SSH[@]}" "$PROXMOX" "qm reboot $id" < /dev/null
      wait_ssh "${NODE_IPS[$i]}"
      on_node "${NODE_IPS[$i]}" "command -v k3s" < /dev/null > /dev/null 2>&1 && wait_node_ready "${NODE_NAMES[$i]}"
    done
  done
}

# --- cluster ----------------------------------------------------------------------------------

# What every node needs, VM or physical machine: the modules of the kernel's load balancer (IPVS,
# used by kube-proxy) and the watchdog, which restarts the machine if its system freezes.
prepare_node() {   # prepare_node IP
  local agent=""
  [ "$MACHINES" = proxmox ] && agent=qemu-guest-agent
  on_node "$1" "
    cloud-init status --wait > /dev/null 2>&1 || true   # first boot of a VM: still installing
    export DEBIAN_FRONTEND=noninteractive
    apt-get -o DPkg::Lock::Timeout=300 update -q > /dev/null
    apt-get -o DPkg::Lock::Timeout=300 install -y -q ipvsadm ipset curl openssl $agent > /dev/null
    [ -z '$agent' ] || systemctl start qemu-guest-agent
    printf '%s\n' ip_vs ip_vs_rr ip_vs_wrr ip_vs_sh nf_conntrack br_netfilter overlay > /etc/modules-load.d/k3s.conf
    for m in ip_vs ip_vs_rr ip_vs_wrr ip_vs_sh nf_conntrack br_netfilter overlay; do modprobe \$m; done
    mkdir -p /etc/systemd/system.conf.d
    printf '[Manager]\nRuntimeWatchdogSec=%s\nRebootWatchdogSec=2min\n' '${WATCHDOG_SEC:-30s}' > /etc/systemd/system.conf.d/watchdog.conf
    systemctl daemon-reexec"
}

k3s_config() {   # k3s_config IP
  cat <<EOF
# Written by deploy/setup.sh from deploy/config.sh. Do not edit by hand.
node-ip: $1
tls-san: [$1]
# No servicelb nor traefik: the virtual IPs come from MetalLB, the entries are Envoy.
disable: [servicelb, traefik]
# IPVS with strict ARP: required by MetalLB in L2 mode.
kube-proxy-arg: [proxy-mode=ipvs, ipvs-strict-arp=true]
# Take a silent node as lost after $NODE_GRACE (default: ~50 s).
kube-controller-manager-arg: [node-monitor-grace-period=$NODE_GRACE]
write-kubeconfig-mode: "0600"
EOF
}

# Installs k3s, or installs it again when its configuration changed. One node at a time, each
# ready before the next, so the cluster never loses its control plane.
install_k3s() {   # install_k3s IP NAME TOKEN [FIRST-IP]   (without FIRST-IP: creates the cluster)
  local ip=$1 name=$2 token=$3 first=${4:-} mode config
  if [ -z "$first" ]; then mode="--cluster-init"; else mode="--server https://$first:6443"; fi
  config=$(k3s_config "$ip")
  if on_node "$ip" "command -v k3s > /dev/null && cmp -s /etc/rancher/k3s/config.yaml -" <<< "$config"; then
    echo "k3s on $name: installed, configuration unchanged"
    return
  fi
  log "Installing or reconfiguring k3s $K3S_VERSION on $name"
  on_node "$ip" "mkdir -p /etc/rancher/k3s && cat > /etc/rancher/k3s/config.yaml" <<< "$config"
  on_node "$ip" "curl -sfL https://get.k3s.io | INSTALL_K3S_VERSION='$K3S_VERSION' K3S_TOKEN='$token' sh -s - server $mode > /dev/null"
  wait_node_ready "$name"
}

install_metallb() {
  log "MetalLB $METALLB_VERSION (virtual IPs $VIP_POOL)"
  kube apply -f "https://raw.githubusercontent.com/metallb/metallb/$METALLB_VERSION/config/manifests/metallb-native.yaml" > /dev/null
  kube -n metallb-system rollout status deploy/controller --timeout=300s
  kube -n metallb-system rollout status ds/speaker --timeout=300s
  # The cluster is AISafe's: address pools from before (e.g. a proof of concept) would overlap.
  kube -n metallb-system delete ipaddresspools,l2advertisements --field-selector metadata.name!=aisafe > /dev/null
  # MetalLB checks its configuration; right after it starts, the check may not answer yet.
  for _ in $(seq 30); do
    kube apply -f - > /dev/null 2>&1 <<EOF && return
apiVersion: metallb.io/v1beta1
kind: IPAddressPool
metadata:
  name: aisafe
  namespace: metallb-system
spec:
  addresses: ["$VIP_POOL"]
---
apiVersion: metallb.io/v1beta1
kind: L2Advertisement
metadata:
  name: aisafe
  namespace: metallb-system
spec:
  ipAddressPools: [aisafe]
EOF
    sleep 2
  done
  echo "Could not configure MetalLB's virtual IPs." >&2
  return 1
}

stage_cluster() {
  local i first=${NODE_IPS[0]} token
  [ "$MACHINES" != docker ] || return 0   # k3s came with the container; no virtual IPs to hand out
  for ip in "${NODE_IPS[@]}"; do
    log "Preparing node $ip"
    prepare_node "$ip"
  done
  if on_node "$first" "test -f /var/lib/rancher/k3s/server/token" 2> /dev/null; then
    token=$(on_node "$first" "cat /var/lib/rancher/k3s/server/token")
  else
    token=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')
  fi
  install_k3s "$first" "${NODE_NAMES[0]}" "$token"
  for i in "${!NODE_IPS[@]}"; do
    [ "$i" -eq 0 ] || install_k3s "${NODE_IPS[$i]}" "${NODE_NAMES[$i]}" "$token" "$first"
  done
  for name in "${NODE_NAMES[@]}"; do wait_node_ready "$name"; done
  # The vigia finds each node's machine by this label
  if [ "$MACHINES" = proxmox ]; then
    for i in "${!NODE_NAMES[@]}"; do
      kube label node "${NODE_NAMES[$i]}" "aisafe/machine=${VM_IDS[$i]}" --overwrite > /dev/null
    done
  fi
  install_metallb
}

# --- app --------------------------------------------------------------------------------------

# Sets IMAGE_PREFIX, IMAGE_TAG and IMAGE_PULL_POLICY for the manifests.
SERVICES=(aircraft-maintenance airports-routes flight-ops)
prepare_images() {
  local version svc commit token
  if [ "$MACHINES" = docker ]; then
    log "Building the images (Dockerfile) and loading them into the cluster"
    for svc in "${SERVICES[@]}"; do
      docker build -q --build-arg "SERVICE=$svc" -t "aisafe/$svc:k3s" "$REPO_DIR" > /dev/null
    done
    # The tag is the content of the three: the cluster only restarts what runs them when they change
    IMAGE_TAG=$(for svc in "${SERVICES[@]}"; do docker image inspect -f '{{.Id}}' "aisafe/$svc:k3s"; done | hash16)
    IMAGE_PREFIX=aisafe IMAGE_PULL_POLICY=Never
    for svc in "${SERVICES[@]}"; do
      docker tag "aisafe/$svc:k3s" "aisafe/$svc:$IMAGE_TAG"
      docker save "aisafe/$svc:$IMAGE_TAG" | on_node "${NODE_IPS[0]}" "ctr images import -" > /dev/null
      docker rmi "aisafe/$svc:$IMAGE_TAG" > /dev/null   # only the name: aisafe/<service>:k3s stays
    done
    return
  fi
  if [ "$IMAGES" = local ]; then
    version=$(sed -n 's:.*<version>\(.*-SNAPSHOT\)</version>.*:\1:p' "$REPO_DIR/pom.xml" | head -1)
    log "Building the images here (Java 25)"
    (cd "$REPO_DIR" && ./mvnw -q -B -pl aircraft-maintenance,airports-routes,flight-ops -am -DskipTests package jib:buildTar)
    for ip in "${NODE_IPS[@]}"; do
      for svc in "${SERVICES[@]}"; do
        log "Copying aisafe/$svc:$version to $ip"
        on_node "$ip" "k3s ctr images import -" < "$REPO_DIR/$svc/target/jib-image.tar" > /dev/null
      done
    done
    IMAGE_PREFIX=aisafe IMAGE_TAG=$version IMAGE_PULL_POLICY=Never
    return
  fi
  # ghcr: the images of one commit (GitHub Actions tags each build with its commit); a branch
  # stands for its latest commit on GitHub.
  commit=$IMAGE_TAG
  if ! [[ $commit =~ ^[0-9a-f]{40}$ ]]; then
    commit=$(git ls-remote "https://github.com/$GITHUB_REPO" "refs/heads/$IMAGE_TAG" | cut -f1)
    [ -n "$commit" ] || { echo "Branch $IMAGE_TAG not found on github.com/$GITHUB_REPO." >&2; return 1; }
  fi
  IMAGE_PREFIX=ghcr.io/$(tr '[:upper:]' '[:lower:]' <<< "$GITHUB_REPO") IMAGE_TAG=$commit IMAGE_PULL_POLICY=IfNotPresent
  for svc in "${SERVICES[@]}"; do
    token=$(curl -sf "https://ghcr.io/token?scope=repository:${IMAGE_PREFIX#ghcr.io/}/$svc:pull" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p') || true
    if ! curl -sf -o /dev/null -H "Authorization: Bearer $token" \
        -H 'Accept: application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json' \
        "https://ghcr.io/v2/${IMAGE_PREFIX#ghcr.io/}/$svc/manifests/$commit"; then
      echo "No public image $IMAGE_PREFIX/$svc:$commit yet: GitHub Actions builds it after the push" \
        "(see the Images workflow), and the package must be public." >&2
      return 1
    fi
  done
  echo "Images of commit $commit"
}

# A random password of letters and digits (also usable as the Erlang cookie).
random_secret() {
  head -c 64 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 32
}

# RabbitMQ users, created inside a broker from the Secret mounted there: no password goes through
# this computer, the node or a command line outside the broker. Each service may only declare and use its own exchange and queues,
# the shared exchanges of commands and dead letters, and the events of the services it reads.
RABBITMQ_USERS="aircraft-maintenance airports-routes flight-ops postman"
rabbitmq_users() {
  local existing user
  ctl() { kube -n aisafe exec rabbitmq-0 -c rabbitmq -- rabbitmqctl -q "$@" < /dev/null; }
  existing=$(ctl list_users --no-table-headers | cut -f1)
  for user in $RABBITMQ_USERS; do
    # The password is read inside the broker, from the Secret mounted there (rabbitmq.yaml), and
    # never leaves it. rabbitmqctl does not read a password from its input there, so it is given as
    # an argument, inside the broker only, where the same Secret is already readable.
    grep -qx "$user" <<< "$existing" || kube -n aisafe exec rabbitmq-0 -c rabbitmq -- \
      sh -c "rabbitmqctl -q add_user $user \"\$(cat /etc/aisafe-rabbitmq/$user-password)\"" < /dev/null > /dev/null
  done
  permit() {   # permit USER EXCHANGES-IT-READS (other services, separated by |)
    local own="$1\\..*|aisafe\\.commands|aisafe\\.dead-letter" reads=""
    [ -z "$2" ] || reads="|($2)\\.events"
    ctl set_permissions -p / "$1" "^($own$reads)\$" "^($own|amq\\.default)\$" "^($own$reads|amq\\.rabbitmq\\.reply-to.*)\$"
  }
  permit aircraft-maintenance ""
  permit airports-routes "aircraft-maintenance"
  permit flight-ops "aircraft-maintenance|airports-routes"
  # The Postman tests: their own queues, bound to the events of every service; nothing else
  ctl set_permissions -p / postman '^postman\..*$' '^postman\..*$' '^(postman\..*|.*\.events)$'
  ctl set_user_tags postman management
}

# The certificates (deploy/pki, made on this computer), each as the Secret tls-<component>
certificates() {
  local vip ips="" name out=$DEPLOY_DIR/pki/out
  for vip in $VIP_AIRCRAFT_MAINTENANCE $VIP_AIRPORTS_ROUTES $VIP_FLIGHT_OPS $VIP_LOGIN $VIP_RABBITMQ; do
    [[ ! $vip =~ ^[0-9.]+$ ]] || ips+="$vip "
  done
  # The nodes, for the ports of single replicas
  for vip in "${NODE_IPS[@]}"; do
    [[ ! $vip =~ ^[0-9.]+$ ]] || ips+="$vip "
  done
  CERT_IPS=$ips "$DEPLOY_DIR/pki/make-certs.sh"
  for name in "${SERVICES[@]}" rabbitmq keycloak entry postgres-aircraft-maintenance postgres-airports-routes postgres-flight-ops; do
    secret_yaml aisafe "tls-$name" "tls.crt=$(cat "$out/$name.crt")" "tls.key=$(cat "$out/$name.key")" "ca.crt=$(cat "$out/ca.crt")"
    echo ---
  done | kube apply -f - > /dev/null
}

# The manifest FILE with the values of deploy/config.sh. One node: without virtual IPs (no MetalLB)
# when it is a container, and with a single RabbitMQ broker.
manifest() {   # manifest FILE [SED-ARGS...]
  local file=$1 changes=()
  shift
  [ "$MACHINES" != docker ] || changes+=(-e 's/type: LoadBalancer/type: NodePort/' -e '/^  annotations:$/d' -e '/metallb.io/d')
  [ "$BROKERS" = 3 ] || changes+=(-e '/classic_config.nodes.[23] =/d')
  sed -e "s|@VIP_AIRCRAFT_MAINTENANCE@|$VIP_AIRCRAFT_MAINTENANCE|g" -e "s|@VIP_LOGIN@|$VIP_LOGIN|g" \
      -e "s|@VIP_AIRPORTS_ROUTES@|$VIP_AIRPORTS_ROUTES|g" -e "s|@VIP_FLIGHT_OPS@|$VIP_FLIGHT_OPS|g" \
      -e "s|@VIP_RABBITMQ@|$VIP_RABBITMQ|g" ${changes[@]+"${changes[@]}"} "$@" "$DEPLOY_DIR/$file"
}

stage_app() {
  local user svc pki=$DEPLOY_DIR/pki/out
  local rabbitmq_secrets=()
  : "${VIP_AIRPORTS_ROUTES:?missing in deploy/config.sh: add it from deploy/config.example.sh}"
  : "${VIP_FLIGHT_OPS:?missing in deploy/config.sh: add it from deploy/config.example.sh}"
  : "${VIP_RABBITMQ:?missing in deploy/config.sh: add it from deploy/config.example.sh}"
  if [ "$(kube -n aisafe get service flight-ops-live -o 'jsonpath={.spec.selector.color}' < /dev/null 2> /dev/null)" = green ]; then
    echo "The clients of flight-ops are on Green: end that deployment first (deploy/blue-green.sh finish or rollback)." >&2
    return 1
  fi
  prepare_images
  log "Namespace, certificates, passwords and the entries' configuration"
  kube create namespace aisafe --dry-run=client -o yaml | kube apply -f - > /dev/null
  certificates
  # The user admin has its own password, apart from the one of the other test users
  if ! kube -n aisafe get secret keycloak-realm > /dev/null 2>&1; then
    secret_yaml aisafe keycloak-realm "admin-username=kcadmin" "admin-password=$(random_secret)" \
      "admin-user-password=$(random_secret)" "users-password=$(random_secret)" \
      "aircraft-maintenance=$(random_secret)" "airports-routes=$(random_secret)" "flight-ops=$(random_secret)" \
      | kube apply -f - > /dev/null
  fi
  if ! kube -n aisafe get secret aisafe-rabbitmq > /dev/null 2>&1; then
    rabbitmq_secrets=("erlang-cookie=$(random_secret)" "admin-password=$(random_secret)")
    for user in $RABBITMQ_USERS; do
      rabbitmq_secrets+=("$user-password=$(random_secret)")
    done
    secret_yaml aisafe aisafe-rabbitmq "${rabbitmq_secrets[@]}" | kube apply -f - > /dev/null
  fi
  if ! kube -n aisafe get secret aisafe-postgres > /dev/null 2>&1; then
    secret_yaml aisafe aisafe-postgres "aircraft-maintenance-password=$(random_secret)" \
      "airports-routes-password=$(random_secret)" "flight-ops-password=$(random_secret)" | kube apply -f - > /dev/null
  fi
  save_entry_cert
  kube -n aisafe create configmap entry --from-file=envoy.yaml=/dev/stdin --dry-run=client -o yaml \
    < "$DEPLOY_DIR/manifests/envoy.yaml" | kube apply -f - > /dev/null

  kube -n aisafe create configmap keycloak-realm --from-file=realm-aisafe.json=/dev/stdin --dry-run=client -o yaml \
    < "$DEPLOY_DIR/keycloak/realm-aisafe.json" | kube apply -f - > /dev/null

  log "Keycloak, RabbitMQ ($BROKERS) and its users, and PostgreSQL (event store, departure slots, Saga state)"
  manifest keycloak/keycloak.yaml \
    -e "s|@KEYCLOAK_CONFIG_HASH@|$(hash16 < "$pki/keycloak.crt")|" | kube apply -f - > /dev/null
  manifest manifests/rabbitmq.yaml -e "s/^  replicas: 3$/  replicas: $BROKERS/" \
    -e "s|@RABBITMQ_CONFIG_HASH@|$(cat "$DEPLOY_DIR/manifests/rabbitmq.yaml" "$pki/rabbitmq.crt" | hash16)|" | kube apply -f - > /dev/null
  manifest manifests/postgres.yaml | kube apply -f - > /dev/null
  for svc in "${SERVICES[@]}"; do
    kube -n aisafe rollout status "statefulset/postgres-$svc" --timeout=600s
  done
  kube -n aisafe rollout status statefulset/rabbitmq --timeout=900s
  rabbitmq_users
  # Before the services: they fetch its public keys and ask it for their own tokens
  kube -n aisafe rollout status statefulset/keycloak --timeout=900s

  log "The services and the entries"
  manifest manifests/aisafe.yaml \
    -e "s|@IMAGE_PREFIX@|$IMAGE_PREFIX|g" -e "s|@IMAGE_TAG@|$IMAGE_TAG|g" -e "s|@IMAGE_PULL_POLICY@|$IMAGE_PULL_POLICY|g" \
    -e "s|@SERVICES_CONFIG_HASH@|$(cat "$pki/ca.crt" "$pki"/{aircraft-maintenance,airports-routes,flight-ops}.crt | hash16)|g" \
    -e "s|@ENTRY_CONFIG_HASH@|$(cat "$DEPLOY_DIR/manifests/envoy.yaml" "$pki/entry.crt" | hash16)|g" | kube apply -f - > /dev/null
  # Images built with Maven keep their name from one build to the next: restart to run the new ones.
  # The others have a new name when they change, so applying already restarted what changed.
  if [ "$IMAGES" = local ] && [ "$MACHINES" != docker ]; then
    kube -n aisafe rollout restart statefulset/aircraft-maintenance statefulset/airports-routes statefulset/flight-ops > /dev/null
  fi
  for svc in "${SERVICES[@]}"; do
    kube -n aisafe rollout status "statefulset/$svc" --timeout=900s
  done
  kube -n aisafe rollout status daemonset/entry --timeout=300s
  # The query replicas, when there are any, run the same image as the members
  if kube -n aisafe get statefulset airports-routes-read < /dev/null > /dev/null 2>&1; then stage_autoscaling; fi
}

# --- autoscaling ------------------------------------------------------------------------------

stage_autoscaling() {
  local image policy
  log "Query replicas of airports-routes and their autoscaler"
  # k3s brings the metrics-server, which measures the pods. A cluster in a container made before this stage
  # existed was made without it, and that is only decided when it is made.
  if ! kube -n kube-system get deployment metrics-server < /dev/null > /dev/null 2>&1; then
    echo "This cluster has no metrics-server, so nothing can measure the pods. With MACHINES=docker, make the" \
      "cluster again: deploy/teardown.sh, then deploy/setup.sh (its data is lost)." >&2
    return 1
  fi
  kube -n kube-system rollout status deployment/metrics-server --timeout=300s < /dev/null
  image=$(kube -n aisafe get statefulset airports-routes -o 'jsonpath={.spec.template.spec.containers[0].image}' < /dev/null)
  policy=$(kube -n aisafe get statefulset airports-routes -o 'jsonpath={.spec.template.spec.containers[0].imagePullPolicy}' < /dev/null)
  manifest manifests/autoscaling.yaml -e "s|@IMAGE@|$image|" -e "s|@IMAGE_PULL_POLICY@|$policy|" \
    -e "s|@SERVICES_CONFIG_HASH@|$(cat "$DEPLOY_DIR/pki/out"/{ca,airports-routes}.crt | hash16)|" | kube apply -f - > /dev/null
  kube -n aisafe rollout status statefulset/airports-routes-read --timeout=600s < /dev/null
  kube -n aisafe get hpa airports-routes-read < /dev/null
}

# --- vigia ------------------------------------------------------------------------------------

stage_vigia() {
  local driver=none access
  [ "$MACHINES" != docker ] || return 0   # no machines to watch
  log "Vigia (watcher of the machines)"
  kube create namespace aisafe-vigia --dry-run=client -o yaml | kube apply -f - > /dev/null
  if [ "$MACHINES" = proxmox ]; then
    driver=proxmox
    access=$(on_proxmox "$DEPLOY_DIR/proxmox/vigia-access.sh")
    on_node "${NODE_IPS[0]}" "curl -s -o /dev/null --max-time 5 -k https://$PROXMOX_API_IP:8006/" \
      || { echo "The nodes cannot reach the Proxmox API at $PROXMOX_API_IP:8006: the vigia needs it." >&2; return 1; }
    secret_yaml aisafe-vigia vigia-proxmox \
      "token=$(sed -n 's/^token=//p' <<< "$access")" \
      "host=$(sed -n 's/^host=//p' <<< "$access")" \
      "ca.pem=$(sed -n 's/^ca=//p' <<< "$access" | base64 --decode)" \
      | kube apply -f - > /dev/null
  fi
  kube -n aisafe-vigia create configmap vigia --dry-run=client -o yaml \
    --from-file=vigia.sh=/dev/stdin --from-literal=machine-driver="$driver" \
    --from-literal=revive-timeout="$REVIVE_TIMEOUT" --from-literal=proxmox-ip="${PROXMOX_API_IP:-}" \
    < "$DEPLOY_DIR/vigia/vigia.sh" | kube apply -f - > /dev/null
  sed "s|@VIGIA_CONFIG_HASH@|$(cat "$DEPLOY_DIR/vigia/vigia.sh" "$CONFIG" | hash16)|" \
    "$DEPLOY_DIR/vigia/vigia.yaml" | kube apply -f - > /dev/null
  # A new token for Proxmox was made above: the vigias must read it again
  kube -n aisafe-vigia rollout restart daemonset/vigia > /dev/null
  kube -n aisafe-vigia rollout status daemonset/vigia --timeout=300s
}

# --- check ------------------------------------------------------------------------------------

# A ConfigMap as YAML, with these files
config_map() {   # config_map NAMESPACE NAME FILE...
  printf 'apiVersion: v1\nkind: ConfigMap\nmetadata:\n  name: %s\n  namespace: %s\ndata:\n' "$2" "$1"
  shift 2
  local file
  for file in "$@"; do
    printf '  %s: |\n' "$(basename "$file")"
    sed 's/^/    /' "$file"
  done
}

stage_observability() {
  local dir=$DEPLOY_DIR/observability out=$DEPLOY_DIR/pki/out tool
  log "Prometheus, Grafana, Loki and Jaeger"
  kube create namespace observability --dry-run=client -o yaml | kube apply -f - > /dev/null
  certificates
  if ! kube -n observability get secret grafana > /dev/null 2>&1; then
    secret_yaml observability grafana "admin-password=$(random_secret)" | kube apply -f - > /dev/null
  fi
  {
    for tool in prometheus grafana; do
      secret_yaml observability "tls-$tool" "tls.crt=$(cat "$out/$tool.crt")" "tls.key=$(cat "$out/$tool.key")" "ca.crt=$(cat "$out/ca.crt")"
      echo ---
    done
    config_map observability prometheus "$dir/prometheus.yml" "$dir/alerts.yml"
    echo ---; config_map observability loki "$dir/loki.yaml"
    echo ---; config_map observability fluent-bit "$dir/fluent-bit.yaml"
    echo ---; config_map observability grafana-datasources "$dir/datasources.yaml"
    echo ---; config_map observability grafana-dashboards "$dir/dashboards.yaml" "$dir/aisafe.json"
    echo ---; sed "s|@OBSERVABILITY_CONFIG_HASH@|$(cat "$dir"/* "$out/prometheus.crt" "$out/grafana.crt" | hash16)|" "$DEPLOY_DIR/manifests/observability.yaml"
  } | kube apply -f - > /dev/null
  for tool in deployment/prometheus deployment/loki deployment/jaeger deployment/grafana daemonset/fluent-bit; do
    kube -n observability rollout status "$tool" --timeout=600s
  done
  if [ "$MACHINES" = docker ]; then tool=localhost:10447; else tool=${NODE_IPS[0]}:30447; fi
  echo "Grafana: https://$tool (user admin; password: NAMESPACE=observability deploy/secret.sh grafana admin-password)"
}

stage_check() {
  log "Waiting until everything is normal"
  wait_normal 900
  log "Trying the services as a client, with a token from Keycloak"
  save_entry_cert
  local try
  # Right after the pods are ready, the entries may still be finding them: try for a minute.
  # shellcheck disable=SC2016
  try='
    read -r password
    ca=$(mktemp); cat > "$ca"
    get() { curl -sf --cacert "$ca" --max-time 10 "$@"; }
    for _ in $(seq 30); do
      token=$(printf "grant_type=password&client_id=aisafe-cli&username=atcc&password=%s" "$password" |
        get -d @- "https://$LOGIN/realms/aisafe/protocol/openid-connect/token" | sed -n "s/.*\"access_token\":\"\([^\"]*\)\".*/\1/p") || true
      if [ -n "$token" ] && get -o /dev/null -H "Authorization: Bearer $token" "https://$AM/api/aircrafts" &&
          get -o /dev/null -H "Authorization: Bearer $token" "https://$AR/api/routes/search" &&
          get -o /dev/null -H "Authorization: Bearer $token" "https://$FO/api/flights?aircraftId=CS-TKA"; then
        exit 0
      fi
      sleep 2
    done
    echo "No token from https://$LOGIN, or no answer from https://$AM, https://$AR or https://$FO, for a minute." >&2
    exit 1'
  try="LOGIN=$VIP_LOGIN AM=$VIP_AIRCRAFT_MAINTENANCE AR=$VIP_AIRPORTS_ROUTES FO=$VIP_FLIGHT_OPS;$try"
  {
    kube -n aisafe get secret keycloak-realm -o 'jsonpath={.data.users-password}' < /dev/null | base64 -d
    echo
    cat "$ENTRY_CERT"
  } | if [ "$MACHINES" = docker ]; then bash -euo pipefail -c "$try"; else on_node "${NODE_IPS[0]}" "$try"; fi
  kube get nodes -o wide
  kube -n aisafe get pods -o wide
  cat <<EOF

AISafe is up:
  aircraft-maintenance  https://$VIP_AIRCRAFT_MAINTENANCE   (Swagger: /swagger-ui.html)
  airports-routes       https://$VIP_AIRPORTS_ROUTES   (Swagger: /swagger-ui.html)
  flight-ops            https://$VIP_FLIGHT_OPS   (Swagger: /swagger-ui.html)
  Keycloak              https://$VIP_LOGIN
  RabbitMQ              https://$VIP_RABBITMQ
Their certificates are signed by the group's CA: clients trust it with deploy/entry.crt (curl --cacert deploy/entry.crt).
Passwords: deploy/secret.sh keycloak-realm users-password (the user admin: admin-user-password).
Tests (Postman collections and TLS checks): deploy/test.sh
To check that no request fails while machines and replicas fail, from a computer that reaches
these addresses: deploy/manifests/failure-test.sh
EOF
}

stages=("$@")
[ "${#stages[@]}" -gt 0 ] || stages=(machines cluster app vigia check)
for stage in "${stages[@]}"; do
  case $stage in
    machines | cluster | app | vigia | check | observability | autoscaling) "stage_$stage" ;;
    *) echo "Unknown stage: $stage (machines, cluster, app, vigia, check, observability, autoscaling)" >&2; exit 1 ;;
  esac
done
