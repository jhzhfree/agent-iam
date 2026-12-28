#!/usr/bin/env bash
# Exercise the deployed route configuration against a local HTTP fixture.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
container=''
cleanup() {
  if [[ -n "$container" ]]; then docker stop -t 2 "$container" >/dev/null || true; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
cat >"$work/upstream.conf" <<'NGINX'
server {
 listen 127.0.0.1:8081;
 location = /health { default_type application/json; return 200 '{"status":"UP"}'; }
 location = /api/check { return 200 'api'; }
}
NGINX
container=$(docker run -d --rm --add-host control-plane:127.0.0.1 -p 127.0.0.1::80 \
  -v "$PWD/console-web/nginx.conf:/etc/nginx/conf.d/default.conf:ro" \
  -v "$work/upstream.conf:/etc/nginx/conf.d/upstream.conf:ro" \
  nginx:1.28-alpine@sha256:a8b39bd9cf0f83869a2162827a0caf6137ddf759d50a171451b335cecc87d236)
origin="http://$(docker port "$container" 80/tcp)"
get() {
  curl --noproxy '*' -fsS --retry 5 --retry-connrefused --max-time 5 "$origin$1"
}
test "$(get /health)" = '{"status":"UP"}'
test "$(get /api/check)" = api
get / >"$work/index"
test -s "$work/index"
get /console | cmp - "$work/index"
echo 'IAM Nginx health, API and SPA routes passed'
