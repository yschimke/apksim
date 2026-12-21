#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" glasses
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-glasses.XXXXXX")"
PORT=17630
"$ROOT/apksim" --headless --control "$PORT" --plugin glasses "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'glasses mode AMBIENT' 'glasses gesture swipe-forward' 'glasses battery 72' 'glasses status')"
echo "$OUT"
grep -q "mode=AMBIENT" <<<"$OUT"
grep -q "lastGesture=swipe-forward" <<<"$OUT"
grep -q "battery=72%" <<<"$OUT"
echo "plugin-glasses-check: ALL PASSED"
