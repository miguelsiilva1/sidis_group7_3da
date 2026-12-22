# shellcheck shell=bash
# Sourced by deploy/test.sh and deploy/compose/test.sh: runs one Postman collection with newman (Node.js).
# newman shows a certificate of the group's CA ("postman"), which the ports of single replicas ask for.
NEWMAN_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# The lines NAME=VALUE of the input go over the environment "AISafe local". They have passwords: they go
# in a file only this user can read, deleted at the end, and not in the command, which others can see.
run_collection() (   # run_collection NAME < VALUES
  env=$(mktemp)
  trap 'rm -f "${env:?}"' EXIT
  node -e '
    const fs = require("fs");
    const env = JSON.parse(fs.readFileSync(process.argv[1], "utf8"));
    for (const line of fs.readFileSync(0, "utf8").split("\n").filter(Boolean)) {
      const at = line.indexOf("="), key = line.slice(0, at), value = line.slice(at + 1);
      env.values = env.values.filter(v => v.key !== key).concat({ key, value, enabled: true });
    }
    fs.writeFileSync(process.argv[2], JSON.stringify(env));
  ' "$NEWMAN_DIR/../docs/postman/aisafe-local.postman_environment.json" "$env" || exit 1
  npx --yes newman@6 run "$NEWMAN_DIR/../docs/postman/aisafe-$1.postman_collection.json" -e "$env" \
    --ssl-extra-ca-certs "$NEWMAN_DIR/pki/out/ca.crt" \
    --ssl-client-cert "$NEWMAN_DIR/pki/out/postman.crt" --ssl-client-key "$NEWMAN_DIR/pki/out/postman.key" \
    --reporters cli --reporter-cli-no-console < /dev/null
)
