#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-home
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-home.XXXXXX")"
PORT=17626
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-home "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'gmshome add-device plug-1 SmartPlug OUTLET' 'gmshome toggle lamp-1' 'gmshome thread HomeNet' 'gmshome status')"
echo "$OUT"
grep -q "ok lamp-1=on" <<<"$OUT"
grep -q "devices=2" <<<"$OUT"
grep -q "thread=HomeNet" <<<"$OUT"
echo "plugin-gms-home-check: ALL PASSED"
