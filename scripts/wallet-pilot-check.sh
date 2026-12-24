#!/bin/bash
# The opt-in pilot of Google Pay and Google Wallet's passes, against the unmodified clients of testapks/wallet-fixture (a
# manual check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no pay command, and no pilot class is loaded.
#   2. With it: Google Pay's button, the sheet paid and canceled, the app's callbacks, a pass, a scanned card.
#   3. WalletTest and CallbacksTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/wallet-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/wallet-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/wallet-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/wallet-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep WalletPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-wallet.jar" ]] || fail "work/experimental/gms-wallet.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-wallet-check.XXXXXX")"
PORT=17693
PID=""
drive() { python3 "$ROOT/scripts/drive.py" "$PORT" "$@"; }
stop() {
  [[ -n "$PID" ]] || return 0
  drive quit >/dev/null 2>&1 || true
  wait "$PID" 2>/dev/null || true
  PID=""
}
trap 'stop; rm -rf "$TMP"' EXIT
start() {
  "$ROOT/apksim" --headless --control "$PORT" "$@" "$APK" >"$TMP/log" 2>&1 &
  PID=$!
  for _ in $(seq 1 120); do
    python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && return 0
    kill -0 "$PID" 2>/dev/null || break
    sleep 0.25
  done
  tail -5 "$TMP/log" >&2
  fail "no instance on port $PORT"
}
# Until the app shows TEXT.
shows() {
  for _ in $(seq 1 40); do
    SAID="$(drive nodes)"
    grep -qF -- "$1" <<<"$SAID" && return 0
    sleep 0.25
  done
  fail "the app does not show '$1': $SAID"
}

start --fresh --jvm "-Xlog:class+load"
SAID="$(drive pay)"
grep -q 'unknown command' <<<"$SAID" || fail "the pay command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.WalletPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-wallet --fresh
shows 'ready true'
drive 'tap-text Buy with Google Pay' >/dev/null
shows 'Total  12.00 USD'
shows 'Nothing is charged.'
drive 'tap-text PAY' >/dev/null
shows 'examplePaymentMethodToken'
drive 'tap-text Buy with Google Pay' >/dev/null
shows 'Nothing is charged.'
drive 'tap-text CANCEL' >/dev/null
shows 'pay canceled'
drive 'tap-text REFUSED ONCE' >/dev/null
shows 'Total  15.00 USD'
drive 'rotate right' >/dev/null
sleep 1
shows 'Total  15.00 USD'
drive 'tap-text CONTINUE' >/dev/null
shows 'Try another card'
drive 'tap-text CONTINUE' >/dev/null
shows 'shippingOptionData'
drive 'tap-text SAVE PASS' >/dev/null
shows 'genericObjects 1234.ticket'
drive 'tap-text ADD' >/dev/null
shows 'saved -1'
drive 'tap-text SCAN CARD' >/dev/null
shows '12/2030'
drive 'tap-text USE THIS CARD' >/dev/null
shows 'scanned 4111111111111111'
SAID="$(drive pay)"
grep -qF 'paid=2 passes=ask saved=[genericObjects 1234.ticket]' <<<"$SAID" || fail "what the command says: $SAID"
stop
echo "OK: payments, a pass and a scanned card by hand"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-wallet "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "wallet-pilot-check: ALL PASSED"
