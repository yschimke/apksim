#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" xr
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-xr.XXXXXX")"
PORT=17631
"$ROOT/apksim" --headless --control "$PORT" --plugin xr "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'xr space full' 'xr passthrough 0.5' 'xr pose 0 1.7 -0.5 15 -5' 'xr status')"
echo "$OUT"
grep -q "space=FULL" <<<"$OUT"
grep -q "passthrough=0.50" <<<"$OUT"
grep -q "pose=0.00,1.70,-0.50" <<<"$OUT"
echo "plugin-xr-check: ALL PASSED"
