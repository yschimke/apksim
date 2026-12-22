#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-pay
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-pay.XXXXXX")"
PORT=17624
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-pay "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'pay card MASTERCARD 8888' 'pay next-result cancel' 'pay status')"
echo "$OUT"
grep -q "card=MASTERCARD-8888" <<<"$OUT"
grep -q "outcome=cancel" <<<"$OUT"
echo "plugin-gms-pay-check: ALL PASSED"
