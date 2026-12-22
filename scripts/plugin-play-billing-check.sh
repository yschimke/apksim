#!/bin/bash
# End-to-end verification for the opt-in play-billing plugin (--plugin play-billing).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

echo "==> 1. Build play-billing plugin"
"$ROOT/scripts/build-plugin.sh" play-billing

echo "==> 2. Launch with --plugin play-billing and verify catalog & purchase lifecycle"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-billing-check.XXXXXX")"
PORT=17612
"$ROOT/apksim" --headless --control "$PORT" \
  --plugin play-billing \
  --plugin-opt play-billing.country=GB \
  "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
cleanup() {
  python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true
  wait "$PID" 2>/dev/null || true
  rm -rf "$TMP"
}
trap cleanup EXIT

for _ in $(seq 1 60); do
  if python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1; then break; fi
  sleep 0.5
done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" \
  'billing status' \
  'billing add-product coins_100 inapp $0.99 Coins' \
  'billing catalog' \
  'billing purchase coins_100 inapp' \
  'billing purchases' \
  'billing next-result cancel' \
  'billing status')"
echo "$OUT"
grep -q "country=GB" <<<"$OUT"
grep -q "coins_100" <<<"$OUT"
grep -q "ok purchased coins_100" <<<"$OUT"
grep -q "purchases=1" <<<"$OUT"
grep -q "nextOutcome=1" <<<"$OUT"
echo "plugin-play-billing-check: ALL PASSED"
