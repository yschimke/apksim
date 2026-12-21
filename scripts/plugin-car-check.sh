#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" car
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-car.XXXXXX")"
PORT=17629
"$ROOT/apksim" --headless --control "$PORT" --plugin car "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'car drive MOVING 22.5' 'car battery 65' 'car night on' 'car status')"
echo "$OUT"
grep -q "state=MOVING" <<<"$OUT"
grep -q "speed=22.5mps" <<<"$OUT"
grep -q "battery=65%" <<<"$OUT"
grep -q "night=true" <<<"$OUT"
echo "plugin-car-check: ALL PASSED"
