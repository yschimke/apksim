#!/bin/bash
# End-to-end verification for the opt-in play-core plugin (--plugin play-core).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

echo "==> 1. Build play-core plugin"
"$ROOT/scripts/build-plugin.sh" play-core

echo "==> 2. Launch with --plugin play-core and verify updates, reviews, and install referrer"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-playcore-check.XXXXXX")"
PORT=17614
"$ROOT/apksim" --headless --control "$PORT" \
  --plugin play-core \
  --plugin-opt play-core.availableVersion=42 \
  --plugin-opt play-core.referrer=utm_source=ci \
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
  'playcore status' \
  'playcore update downloaded' \
  'playcore review cancel' \
  'playcore referrer utm_source=campaign1' \
  'playcore status')"
echo "$OUT"
grep -q "update=available:42" <<<"$OUT"
grep -q "referrer=utm_source=ci" <<<"$OUT"
grep -q "installStatus=11" <<<"$OUT"
grep -q "review=cancel" <<<"$OUT"
grep -q "referrer=utm_source=campaign1" <<<"$OUT"
echo "plugin-play-core-check: ALL PASSED"
