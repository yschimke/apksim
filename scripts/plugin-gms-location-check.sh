#!/bin/bash
# End-to-end verification for the opt-in gms-location plugin (--plugin gms-location).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

echo "==> 1. Build gms-location plugin"
"$ROOT/scripts/build-plugin.sh" gms-location

echo "==> 2. Launch with --plugin gms-location and verify core LocationSim bridge + gmsloc commands"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gmsloc-check.XXXXXX")"
PORT=17613
"$ROOT/apksim" --headless --control "$PORT" \
  --plugin gms-location \
  --plugin-opt gms-location.lat=51.5074 \
  --plugin-opt gms-location.lon=-0.1278 \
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
  'gmsloc status' \
  'location 37.7749 -122.4194' \
  'wait 1100' \
  'gmsloc status' \
  'gmsloc fix 48.8566 2.3522 3.0' \
  'gmsloc settings off' \
  'gmsloc status')"
echo "$OUT"
grep -q "last=51.50740,-0.12780" <<<"$OUT"
grep -q "last=37.77490,-122.41940" <<<"$OUT"
grep -qE "coreFixes=[1-9]" <<<"$OUT"
grep -q "last=48.85660,2.35220" <<<"$OUT"
grep -q "settings=off" <<<"$OUT"
grep -q "manualFixes=1" <<<"$OUT"
echo "plugin-gms-location-check: ALL PASSED"
