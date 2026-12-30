#!/usr/bin/env bash
# Build step for the Glama listing (https://glama.ai/mcp/servers/bablsoft/accessflow).
# Glama starts each MCP server alone in a sandbox and reads its tools. AccessFlow needs PostgreSQL,
# Redis and an API key, so this prepares all of them in one throwaway image. Never deploy it:
# see docs/09-deployment.md for real installations.
set -euo pipefail

VERSION="${ACCESSFLOW_VERSION:-latest}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OPT=/opt/accessflow
IMAGE=bablsoft/accessflow-backend

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends ca-certificates curl jq openssl unzip redis-server \
    postgresql postgresql-17-pgvector openjdk-25-jre-headless
rm -rf /var/lib/apt/lists/*

mkdir -p "$OPT"
cp "$HERE/start.sh" "$HERE/bridge.mjs" "$OPT/"

# Take the released jar out of the published image instead of compiling it here.
case "$(uname -m)" in x86_64) ARCH=amd64 ;; aarch64) ARCH=arm64 ;; *) echo "unsupported CPU" >&2; exit 1 ;; esac
TOKEN="$(curl -fsS "https://ghcr.io/token?scope=repository:$IMAGE:pull" | jq -r .token)"
registry() { curl -fsSL -H "Authorization: Bearer $TOKEN" -H "Accept: $2" "https://ghcr.io/v2/$IMAGE/$1"; }
DIGEST="$(registry "manifests/$VERSION" application/vnd.oci.image.index.v1+json |
    jq -r --arg a "$ARCH" '.manifests[] | select(.platform.architecture == $a) | .digest')"
LAYER="$(registry "manifests/$DIGEST" application/vnd.oci.image.manifest.v1+json |
    jq -r '.layers | max_by(.size) | .digest')"
registry "blobs/$LAYER" '*/*' > /tmp/layer.tgz
echo "${LAYER#sha256:}  /tmp/layer.tgz" | sha256sum -c -
tar -xzf /tmp/layer.tgz -C "$OPT" --strip-components=1 app/app.jar
rm /tmp/layer.tgz

# Secrets are generated per image and only ever guard this throwaway instance.
API_KEY="af_$(openssl rand -hex 24)"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$OPT/jwt.pem" 2>/dev/null
cat > "$OPT/env" <<ENV
export MCP_API_KEY=$API_KEY
export ENCRYPTION_KEY=$(openssl rand -hex 32)
export JWT_PRIVATE_KEY="\$(cat $OPT/jwt.pem)"
export DB_URL=jdbc:postgresql://127.0.0.1:5432/accessflow DB_USER=accessflow DB_PASSWORD=accessflow
export AUDIT_DB_USER=accessflow_audit AUDIT_DB_PASSWORD=accessflow_audit
export REDIS_URL=redis://127.0.0.1:6379
# Not 8080: mcp-proxy, which Glama puts in front of the start command, listens there.
export SERVER_PORT=18080
export CORS_ALLOWED_ORIGIN=http://localhost:5173
export ACCESSFLOW_BOOTSTRAP_ENABLED=true
export ACCESSFLOW_BOOTSTRAP_ORGANIZATION_NAME=Glama
export ACCESSFLOW_BOOTSTRAP_ADMIN_DISPLAY_NAME=Admin
export ACCESSFLOW_BOOTSTRAP_ADMIN_EMAIL=admin@glama.invalid
export ACCESSFLOW_BOOTSTRAP_ADMIN_PASSWORD=$(openssl rand -hex 24)
export ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_DISPLAY_NAME=Agent
export ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_EMAIL=agent@glama.invalid
export ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_API_KEY_NAME=glama
export ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_API_KEY=$API_KEY
export ACCESSFLOW_BOOTSTRAP_SERVICE_ACCOUNTS_0_ROLE=READONLY
ENV
chmod 600 "$OPT/env" "$OPT/jwt.pem"

pg_ctlcluster 17 main start
runuser -u postgres -- psql -v ON_ERROR_STOP=1 -c "CREATE ROLE accessflow LOGIN PASSWORD 'accessflow'" \
    -c "CREATE DATABASE accessflow"
for f in "$HERE"/../postgres-init/*.sql; do
    runuser -u postgres -- psql -v ON_ERROR_STOP=1 -d accessflow < "$f"
done
pg_ctlcluster 17 main stop

# First start: runs the migrations now, so the sandbox only pays for a normal boot. It also proves
# that the image answers tools/list.
echo '{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}' | "$OPT/start.sh" > /tmp/tools.json
jq -e '.result.tools | length > 0' /tmp/tools.json
rm /tmp/tools.json
