#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-scanner
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-scanner.XXXXXX")"
PORT=17627
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-scanner "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'scanner barcode 9780141036144 EAN_13' 'scanner doc 3' 'scanner status')"
echo "$OUT"
grep -q "barcode=9780141036144" <<<"$OUT"
grep -q "format=EAN_13" <<<"$OUT"
grep -q "docPages=3" <<<"$OUT"
echo "plugin-gms-scanner-check: ALL PASSED"
