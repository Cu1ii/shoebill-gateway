#!/usr/bin/env bash
set -euo pipefail

# Runs the live full-stack Playwright Headless Chromium UI E2E suite against a
# real Shoebill Gateway instance (backed by Docker MySQL 8 + Redis 7 + RocketMQ 5.5)
# and cleans up all temporary processes and `pw-live-%` test database rows on exit.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GATEWAY_PORT="${GATEWAY_PORT:-18120}"
VITE_PORT="${VITE_PORT:-5175}"
ADMIN_TOKEN="${PLAYWRIGHT_ADMIN_TOKEN:-pw-live-admin-token}"
MYSQL_CONTAINER="${MYSQL_CONTAINER:-shoebill-mysql}"
GATEWAY_LOG="/tmp/shoebill-pw-live-gateway.log"
VITE_LOG="/tmp/shoebill-pw-live-vite.log"

GATEWAY_PID=""
VITE_PID=""

cleanup_db() {
  local props_file="$ROOT_DIR/backend/src/main/resources/application-local.properties"
  local db_pass=""
  if [[ -f "$props_file" ]]; then
    db_pass="$(awk -F= '/^spring\.datasource\.password=/{print $2; exit}' "$props_file" | tr -d '\r')"
  fi
  if docker ps --format '{{.Names}}' 2>/dev/null | grep -qx "$MYSQL_CONTAINER"; then
    local sql="
      DELETE FROM usage_records WHERE user_id IN (SELECT id FROM users WHERE name LIKE 'pw_live_user_%');
      DELETE FROM api_keys WHERE user_id IN (SELECT id FROM users WHERE name LIKE 'pw_live_user_%');
      DELETE FROM users WHERE name LIKE 'pw_live_user_%';
      DELETE FROM group_models WHERE group_id IN (SELECT id FROM user_groups WHERE name LIKE 'pw-live-group-%')
         OR model_id IN (SELECT id FROM models WHERE model_code LIKE 'pw-live-model-%');
      DELETE FROM models WHERE model_code LIKE 'pw-live-model-%';
      DELETE FROM provider_keys WHERE provider_id IN (SELECT id FROM providers WHERE name LIKE 'pw-live-provider-%');
      DELETE FROM providers WHERE name LIKE 'pw-live-provider-%';
      DELETE FROM user_groups WHERE name LIKE 'pw-live-group-%';
    "
    if [[ -n "$db_pass" ]]; then
      docker exec -i -e MYSQL_PWD="$db_pass" "$MYSQL_CONTAINER" mysql -uroot shoebill_gateway <<< "$sql" >/dev/null 2>&1 || true
    else
      docker exec -i "$MYSQL_CONTAINER" mysql -uroot shoebill_gateway <<< "$sql" >/dev/null 2>&1 || true
    fi
  fi
}

cleanup() {
  local status=$?
  if [[ -n "$VITE_PID" ]] && kill -0 "$VITE_PID" 2>/dev/null; then
    pkill -TERM -P "$VITE_PID" 2>/dev/null || true
    kill "$VITE_PID" 2>/dev/null || true
    wait "$VITE_PID" 2>/dev/null || true
  fi
  if [[ -n "$GATEWAY_PID" ]] && kill -0 "$GATEWAY_PID" 2>/dev/null; then
    pkill -TERM -P "$GATEWAY_PID" 2>/dev/null || true
    kill "$GATEWAY_PID" 2>/dev/null || true
    wait "$GATEWAY_PID" 2>/dev/null || true
  fi
  cleanup_db
  exit "$status"
}
trap cleanup EXIT INT TERM

echo "[1/4] Packaging backend jar (skipping tests)..."
(cd "$ROOT_DIR/backend" && mvn -q -DskipTests package)
JAR_FILE="$(ls -1 "$ROOT_DIR"/backend/target/shoebill-gateway-*.jar | grep -v '\.original$' | head -n 1)"
if [[ ! -f "$JAR_FILE" ]]; then
  echo "ERROR: Packaged Shoebill Gateway jar not found under backend/target/" >&2
  exit 1
fi

echo "[2/4] Starting live Shoebill Gateway on 127.0.0.1:${GATEWAY_PORT}..."
java -jar "$JAR_FILE" \
  --server.port="$GATEWAY_PORT" \
  --shoebill.instance.id="gw-pw-live" \
  --shoebill.instance.ingress-url="http://127.0.0.1:${GATEWAY_PORT}" \
  --shoebill.security.admin-token="$ADMIN_TOKEN" \
  >"$GATEWAY_LOG" 2>&1 &
GATEWAY_PID=$!

for i in $(seq 1 60); do
  if curl -sf "http://127.0.0.1:${GATEWAY_PORT}/actuator/health" >/dev/null 2>&1; then
    echo "    Gateway ready on :${GATEWAY_PORT}"
    break
  fi
  if ! kill -0 "$GATEWAY_PID" 2>/dev/null; then
    echo "ERROR: Gateway exited prematurely. Tail of $GATEWAY_LOG:" >&2
    tail -n 50 "$GATEWAY_LOG" >&2
    exit 1
  fi
  sleep 1
done

if ! curl -sf "http://127.0.0.1:${GATEWAY_PORT}/actuator/health" >/dev/null 2>&1; then
  echo "ERROR: Gateway health check timed out. Tail of $GATEWAY_LOG:" >&2
  tail -n 50 "$GATEWAY_LOG" >&2
  exit 1
fi

echo "[3/4] Starting Vite live UI server on 127.0.0.1:${VITE_PORT} (proxy -> :${GATEWAY_PORT})..."
(
  cd "$ROOT_DIR/web"
  VITE_USE_MOCK=false VITE_PROXY_TARGET="http://127.0.0.1:${GATEWAY_PORT}" \
    exec ./node_modules/.bin/vite --port "$VITE_PORT" --strictPort --host 127.0.0.1 \
    >"$VITE_LOG" 2>&1
) &
VITE_PID=$!

for i in $(seq 1 30); do
  if curl -sf "http://127.0.0.1:${VITE_PORT}/" >/dev/null 2>&1; then
    echo "    Vite live UI ready on :${VITE_PORT}"
    break
  fi
  sleep 0.5
done

echo "[4/4] Running Playwright headless Chromium live full-stack E2E suite..."
(
  cd "$ROOT_DIR/web"
  PLAYWRIGHT_LIVE_URL="http://127.0.0.1:${VITE_PORT}" \
  PLAYWRIGHT_GATEWAY_URL="http://127.0.0.1:${GATEWAY_PORT}" \
  PLAYWRIGHT_ADMIN_TOKEN="$ADMIN_TOKEN" \
    npx playwright test --project=live
)
