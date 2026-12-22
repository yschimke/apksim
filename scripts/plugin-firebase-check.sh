#!/bin/bash
# End-to-end verification for the opt-in firebase plugin (--plugin firebase).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

echo "==> 1. Build firebase plugin"
"$ROOT/scripts/build-plugin.sh" firebase

echo "==> 2. Launch with --plugin firebase and verify FCM, Remote Config, and emulator options"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-firebase-check.XXXXXX")"
PORT=17611
"$ROOT/apksim" --headless --control "$PORT" \
  --plugin firebase \
  --plugin-opt firebase.token=tok-ci-42 \
  --plugin-opt firebase.emulatorHost=127.0.0.1 \
  --plugin-opt firebase.firestorePort=8080 \
  --plugin-opt firebase.rc.feature_flag=true \
  "$APK" >"$TMP/run.log" 2>&1 &
PID=$!
cleanup() {
  python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true
  wait "$PID" 2>/dev/null || true
  rm -rf "$TMP"
}
trap cleanup EXIT

for _ in $(seq 1 60); do
  if python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1; then break; fi
  sleep 0.5
done

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" \
  'firebase status' \
  'fcm push title=Hello body=World' \
  'firebase topic subscribe news' \
  'firebase rc set banner_text welcome' \
  'firebase rc list' \
  'firebase status')"
echo "$OUT"
grep -q "token=tok-ci-42" <<<"$OUT"
grep -q "ok push id=sim-msg-1" <<<"$OUT"
grep -q "ok topics=news" <<<"$OUT"
grep -q "feature_flag=true" <<<"$OUT"
grep -q "banner_text=welcome" <<<"$OUT"
grep -q "pushed=1" <<<"$OUT"
echo "plugin-firebase-check: ALL PASSED"
