#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-ads
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-ads.XXXXXX")"
PORT=17621
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-ads --plugin-opt gms-ads.adId=test-ad-id-1 "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'ads status' 'ads fill off' 'ads consent REQUIRED' 'ads reward 25 gems' 'ads status')"
echo "$OUT"
grep -q "adId=test-ad-id-1" <<<"$OUT"
grep -q "fill=false" <<<"$OUT"
grep -q "consent=REQUIRED" <<<"$OUT"
grep -q "reward=25:gems" <<<"$OUT"
echo "plugin-gms-ads-check: ALL PASSED"
