#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-maps
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-maps.XXXXXX")"
PORT=17622
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-maps "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'maps camera 51.5074 -0.1278 16' 'maps type SATELLITE' 'maps add-marker london 51.5074 -0.1278 London' 'maps status')"
echo "$OUT"
grep -q "camera=51.50740,-0.12780" <<<"$OUT"
grep -q "type=SATELLITE" <<<"$OUT"
grep -q "markers=1" <<<"$OUT"
echo "plugin-gms-maps-check: ALL PASSED"
