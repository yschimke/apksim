#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-cast
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-cast.XXXXXX")"
PORT=17623
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-cast "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'cast devices' 'cast connect living-room' 'cast play https://example.com/v.mp4' 'cast volume 0.5' 'cast status')"
echo "$OUT"
grep -q "living-room" <<<"$OUT"
grep -q "connected=living-room" <<<"$OUT"
grep -q "state=PLAYING" <<<"$OUT"
grep -q "vol=0.50" <<<"$OUT"
echo "plugin-gms-cast-check: ALL PASSED"
