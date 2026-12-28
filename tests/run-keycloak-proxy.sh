#!/usr/bin/env bash
# Isolated test stack. No use of an existing IAM database or realm.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
node --check tests/keycloak-proxy.mjs
export GATEWAY_DIR="${GATEWAY_DIR:-$(cd ../ai-governance-gateway && pwd)}"
export CHROMIUM="${PLAYWRIGHT_CHROMIUM_EXECUTABLE:-${CHROMIUM:-}}"
if [[ -z "$CHROMIUM" ]]; then unset CHROMIUM; fi
test -f "$GATEWAY_DIR/web/node_modules/playwright/index.mjs"
jar=control-plane/target/control-plane-0.1.0-alpha.1.jar
test -f "$jar" || { echo "Run mvn package under control-plane first"; exit 1; }
export LAB_DIR
LAB_DIR=$(mktemp -d "${TMPDIR:-/tmp}/iam-e2e.XXXXXXXX")
export IAM_FLEET_DIR="$LAB_DIR/fleet"
mkdir "$IAM_FLEET_DIR"
tag="iam-e2e-${LAB_DIR##*.}"
containers=()
cleanup(){
  if [[ -n "${iam_pid:-}" ]]; then kill "$iam_pid" 2>/dev/null || true; wait "$iam_pid" || true; fi
  for id in "${containers[@]}"; do docker stop -t 5 "$id" >/dev/null || true; done
  python3 -c 'import sys,shutil;shutil.rmtree(sys.argv[1])' "$LAB_DIR"
}
trap cleanup EXIT
mkdir "$LAB_DIR/deploy"
cp deploy/init.py "$LAB_DIR/deploy/"
DIRECTORY_SYNC_SOURCE=lab python3 "$LAB_DIR/deploy/init.py" >/dev/null
"$GATEWAY_DIR/deploy/security/dev-certs.sh" "$LAB_DIR/tls" >/dev/null 2>&1
(cd "$GATEWAY_DIR" && go build -o "$LAB_DIR/guardrails" ./cmd/guardrails && go build -o "$LAB_DIR/register-tools" ./cmd/register-tools)
python3 - <<'PY'
import socket,json,os,pathlib
realm=pathlib.Path(os.environ["LAB_DIR"])/"deploy/generated/management-realm.json"
data=json.loads(realm.read_text())
data["users"].append(dict(data["users"][0],username="reviewer",email="reviewer@example.invalid"))
realm.write_text(json.dumps(data))
workforce=realm.with_name("workforce-realm.json")
employees=json.loads(workforce.read_text())
employees["users"]=[dict(data["users"][0],username=user,email=user+"@example.invalid",realmRoles=[]) for user in ["alice","bob"]]
import copy
business=copy.deepcopy(employees["clients"][0])
business.update(clientId="hr-app",redirectUris=["http://localhost:5173/business/callback"])
business["protocolMappers"][0]["config"]["included.custom.audience"]="agentiam-app-access"
employees["clients"].append(business)
workforce.write_text(json.dumps(employees))
for port in (8080,8081,18443):
    with socket.socket() as s:
        s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
        s.bind(('127.0.0.1',port))
PY
python3 deploy/check-workforce-mfa.py "$LAB_DIR/deploy/generated/workforce-realm.json"
python3 deploy/check-workforce-mfa.py "$LAB_DIR/deploy/generated/management-realm.json" management
export POSTGRES_PASSWORD=$(openssl rand -hex 32)
pg=$(docker run --rm -d --name "$tag-pg" -e POSTGRES_DB=iam -e POSTGRES_PASSWORD -p 127.0.0.1::5432 postgres:17.6-bookworm@sha256:f3bd19c606e442c3d7bdfa8002e03fe260a1023351e0ea4598032022b68dd6e3)
containers+=("$pg")
redis=$(docker run --rm -d --name "$tag-redis" -p 127.0.0.1::6379 redis:7-alpine@sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe)
containers+=("$redis")
kc=$(docker run --rm -d --name "$tag-kc" -p 127.0.0.1:8080:8080 \
  -v "$LAB_DIR/deploy/generated/agents-realm.json:/opt/keycloak/data/import/agents-realm.json:ro" \
  -v "$LAB_DIR/deploy/generated/workforce-realm.json:/opt/keycloak/data/import/workforce-realm.json:ro" \
  -v "$LAB_DIR/deploy/generated/management-realm.json:/opt/keycloak/data/import/management-realm.json:ro" \
  quay.io/keycloak/keycloak:26.8.2@sha256:8671e6d0c04be1cbad611282a4f01180c548af08a2b028686b00245e90c24406 \
  start-dev --import-realm --hostname=http://localhost:8080 --hostname-backchannel-dynamic=true)
containers+=("$kc")
db=$(docker port "$pg" 5432)
cache=$(docker port "$redis" 6379)
export AIGW_DATABASE_URL="postgres://postgres:$POSTGRES_PASSWORD@$db/iam?sslmode=disable"
for i in {1..30}; do docker exec "$pg" pg_isready -U postgres >/dev/null && break; sleep 1; done
(
  db_password=$POSTGRES_PASSWORD
  set -a
  source "$LAB_DIR/.env"
  export DATABASE_PASSWORD="$db_password"
  export DATABASE_URL="jdbc:postgresql://$db/iam" DATABASE_USER=postgres DEV_HTTP=true
  export SPRING_DATA_REDIS_PORT="${cache##*:}" SERVER_ADDRESS=127.0.0.1
  export IAM_HOLD_URL=https://127.0.0.1:18443/api/v1/security/iam/revocation
  export IAM_HOLD_P12="$LAB_DIR/tls/iam.p12" IAM_HOLD_CA="$LAB_DIR/tls/ca.crt"
  export IAM_HOLD_PASSWORD=$(openssl rand -hex 24)
  openssl pkcs12 -export -inkey "$LAB_DIR/tls/iam.key" -in "$LAB_DIR/tls/iam.crt" -out "$IAM_HOLD_P12" -passout env:IAM_HOLD_PASSWORD
  exec java -jar "$jar"
) >"$LAB_DIR/iam.log" 2>&1 &
iam_pid=$!
for path in localhost:8080/realms/agents/.well-known/openid-configuration localhost:8081/health; do
  for i in {1..240}; do
    if ! kill -0 "$iam_pid" 2>/dev/null; then echo "IAM exited during startup"; exit 1; fi
    if curl --noproxy '*' -fs --max-time 3 "http://$path" >/dev/null; then break; fi
    if [[ $i == 240 ]]; then echo "Not ready: $path"; exit 1; fi
    sleep 1
  done
done
kill -0 "$iam_pid"
node --experimental-strip-types tests/keycloak-proxy.mjs
