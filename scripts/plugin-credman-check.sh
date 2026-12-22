#!/bin/bash
# End-to-end verification for the opt-in credman plugin (--plugin credman).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

echo "==> 1. Build credman plugin"
"$ROOT/scripts/build-plugin.sh" credman

echo "==> 2. Launch with --plugin credman and verify cred commands"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-credman-check.XXXXXX")"
PORT=17610
"$ROOT/apksim" --headless --control "$PORT" \
  --plugin credman \
  --plugin-opt credman.user=alice@example.com \
  --plugin-opt credman.password=s3cr3t \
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
  'cred status' \
  'cred add-passkey example.com alice' \
  'cred add-google alice@example.com Alice' \
  'cred list' \
  'cred next-result cancel' \
  'cred status')"
echo "$OUT"
grep -q "cred count=1" <<<"$OUT"
grep -q "password:alice@example.com" <<<"$OUT"
grep -q "passkey:alice@example.com" <<<"$OUT"
grep -q "google:alice@example.com" <<<"$OUT"
grep -q "outcome=cancel" <<<"$OUT"
echo "plugin-credman-check: ALL PASSED"
