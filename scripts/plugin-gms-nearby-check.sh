#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-nearby
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-nearby.XXXXXX")"
PORT=17625
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-nearby "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'nearby add-peer ep1 Tablet' 'nearby connect ep1' 'nearby send ep1 hello' 'nearby status')"
echo "$OUT"
grep -q "peers=1" <<<"$OUT"
grep -q "connected=1" <<<"$OUT"
grep -q "payloads=1" <<<"$OUT"
echo "plugin-gms-nearby-check: ALL PASSED"
