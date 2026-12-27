#!/usr/bin/env bash
# Run in an isolated checkout. Refuse skipped PostgreSQL integration tests.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${IAM_TEST_JDBC:?Provide a disposable PostgreSQL database}"
: "${VITE_KEYCLOAK_URL:?Provide the HTTPS Keycloak origin}"
node -e 'const s=process.env.VITE_KEYCLOAK_URL,u=new URL(s); if(u.protocol!=="https:"||s!==u.origin||/^(localhost|127\.|\[::1\])/.test(u.hostname)) throw Error("Expected a canonical HTTPS origin")'
npm --prefix console-web ci --no-fund --no-audit
npm --prefix console-web run build
(
 cd control-plane
 mvn -B clean package
 python3 - <<'PY'
import pathlib, xml.etree.ElementTree as ET
reports = list(pathlib.Path("target/surefire-reports").glob("TEST-*.xml"))
suites = {ET.parse(p).getroot().get("name"): ET.parse(p).getroot() for p in reports}
for name in ["io.agentiam.GatewayDatabaseTest", "io.agentiam.DirectoryTest",
             "io.agentiam.WorkforceTest", "io.agentiam.GatewayAccessTest"]:
    if name not in suites or int(suites[name].get("tests")) < 1:
        raise SystemExit("Missing required IAM test suite: " + name)
if any(int(s.get(k)) for s in suites.values() for k in ("errors","failures","skipped")):
    raise SystemExit("Failed or skipped IAM tests")
PY
)
(cd connectors && python3 -m unittest test_asset_sync test_coverage_watch test_workflow_inventory test_directory_sync test_group_sync test_scheduled)
