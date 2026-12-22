#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

"$ROOT/scripts/build-plugin.sh" gms-auth
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-gms-auth.XXXXXX")"
PORT=17620
"$ROOT/apksim" --headless --control "$PORT" --plugin gms-auth --plugin-opt gms-auth.email=dev@example.com "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
trap 'python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true; wait "$PID" 2>/dev/null || true; rm -rf "$TMP"' EXIT
for _ in $(seq 1 60); do python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && break; sleep 0.5; done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'plugins' 'auth status' 'auth sign-in alice@example.com Alice' 'auth sms "Your code is 123456"' 'auth status')"
echo "$OUT"
grep -q "plugins=gms-auth" <<<"$OUT"
grep -q "signedIn=true" <<<"$OUT"
grep -q "email=alice@example.com" <<<"$OUT"
grep -q "sms=1" <<<"$OUT"
echo "plugin-gms-auth-check: ALL PASSED"
