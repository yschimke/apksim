#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-utilities
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-utilities.XXXXXX")"
PORT=17628
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-utilities "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'gmsutil blockstore put session tok123' 'gmsutil blockstore get session' 'gmsutil time-offset 5000' 'gmsutil integrity MEETS_STRONG_INTEGRITY' 'gmsutil status')"
echo "$OUT"
grep -q "blockstore session=tok123" <<<"$OUT"
grep -q "trustedTimeOffsetMs=5000" <<<"$OUT"
grep -q "integrity=MEETS_STRONG_INTEGRITY" <<<"$OUT"
echo "plugin-gms-utilities-check: ALL PASSED"
