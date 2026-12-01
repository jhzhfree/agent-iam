#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$(pwd)
mkdir -p tests
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
(cd sdk/typescript && npm test) | tee tests/sdk-test-results.txt
mkdir -p "$work/resource" "$work/sdk"
javac --release 8 -d "$work/resource" resource-security/src/main/java/io/agentiam/resource/VerifierClient.java
javac -cp "$work/resource" -d "$work/resource" resource-security/src/test/java/io/agentiam/resource/VerifierClientTest.java
java -cp "$work/resource" io.agentiam.resource.VerifierClientTest | tee tests/java-adapter-test-results.txt
javac --release 21 -d "$work/sdk" sdk/java/src/main/java/io/agentiam/sdk/*.java
javac -cp "$work/sdk" -d "$work/sdk" sdk/java/src/test/java/io/agentiam/sdk/AgentCryptoTest.java
java -cp "$work/sdk" io.agentiam.sdk.AgentCryptoTest | tee tests/java-sdk-test-results.txt
node --test tests/demo-mcp.test.mjs | tee tests/demo-test-results.txt
python3 - <<'PY'
import json,pathlib,xml.etree.ElementTree as ET
r=pathlib.Path('.')
assert set(json.loads((r/'console-web/src/zh.json').read_text()))==set(json.loads((r/'console-web/src/en.json').read_text()))
for p in r.rglob('*.xml'): ET.parse(p)
print('PASS: locale key parity and XML parsing')
PY
