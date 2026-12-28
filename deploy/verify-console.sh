#!/usr/bin/env bash
# Use the Playwright installation from the verified gateway checkout.
set -euo pipefail
cd "$(dirname "$0")/.."
export GATEWAY_DIR="$(realpath "${1:?gateway checkout required}")"
export CHROMIUM="${PLAYWRIGHT_CHROMIUM_EXECUTABLE:-${CHROMIUM:-}}"
if [[ -z "$CHROMIUM" ]]; then unset CHROMIUM; fi
test -f "$GATEWAY_DIR/web/node_modules/playwright/index.mjs"
for suite in certification-console enterprise-scope scope-review connector-console fleet-console role-console shell-console; do
  echo "IAM console: $suite"
  node "tests/$suite.mjs"
done
