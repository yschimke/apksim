#!/bin/bash
# The opt-in pilot of Google's smaller services, against the unmodified clients of testapks/utilities-fixture (a manual
# check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no advertising id, and no pilot class is loaded.
#   2. With it: the ids and a stored block are still there after a relaunch, a referrer given at launch, a code typed into
#      the scanner's screen and one from the command, and an SMS the user is asked about.
#   3. UtilitiesTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/utilities-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/utilities-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/utilities-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/utilities-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep UtilitiesPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-utilities.jar" ]] || fail "work/experimental/gms-utilities.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-utilities-check.XXXXXX")"
PORT=17684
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
shows 'ready'
drive 'tap-text Ads' >/dev/null
shows 'ads java.io.IOException'
SAID="$(drive adid)"
grep -q 'unknown command' <<<"$SAID" || fail "the adid command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.UtilitiesPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-utilities --jvm "-Dapksim.play.referrer=utm_source=news"
shows 'ready'
drive 'tap-text Referrer' >/dev/null
shows 'referrer utm_source=news'
drive 'tap-text Ads' >/dev/null
shows 'ads '
IDS="$(drive adid)"
drive 'tap-text Keep' >/dev/null
shows 'stored 6'
stop
start --experimental-gms-utilities
shows 'ready'
[[ "$(drive adid)" == "$IDS" ]] || fail "other ids after a relaunch: $IDS, then $(drive adid)"
drive 'tap-text Kept' >/dev/null
shows 'kept [token=secret]'
echo "OK: the referrer, and what is kept over a relaunch"

drive 'tap-text Scan code' >/dev/null
shows "The code's text"
drive "tap-text The code's text" 'wait 300' 'type typed' 'wait 300' 'tap-text SCAN' >/dev/null
shows 'scanned 256 7 typed'
drive 'tap-text Scan code' >/dev/null
shows "The code's text"
drive rotate 'wait 500' >/dev/null
shows "The code's text"
[[ "$(drive nodes | grep -o 'Scan a code for' | wc -l)" == 1 ]] || fail "two screens after a rotation"
drive 'scan code https://example.com' >/dev/null
shows 'scanned 256 8 https://example.com'
drive rotate 'wait 500' 'tap-text Ask for SMS' >/dev/null
shows 'waiting to ask'
drive 'sms 555 Your code is 1234' >/dev/null
shows 'Allow Utilities fixture to read this message?'
drive 'tap-text ALLOW' >/dev/null
shows 'consent Your code is 1234'
stop
echo "OK: a code typed, one from the command, and an SMS"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-utilities --start-activities "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "utilities-pilot-check: ALL PASSED"
