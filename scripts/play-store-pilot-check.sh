#!/bin/bash
# The opt-in Play Store pilot, against the unmodified billing client of testapks/play-store-fixture (a manual check, like
# fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: billing is unavailable, and no pilot class is loaded.
#   2. With it: a cancelled purchase, one paid later, which is still there after a relaunch, one made away from the app,
#      and products from a file.
#   3. With it: an update found, still known after a relaunch, turned down, downloaded and completed, one made at once,
#      and the review card.
#   4. With it: a Play Integrity token, and the screens that put right what it says.
#   5. BillingTest, UpdateAndReviewTest and IntegrityTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/play-store-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/play-store-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/play-store-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/play-store-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep PlayStorePilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-play-store.jar" ]] || fail "work/experimental/gms-play-store.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-play-store-check.XXXXXX")"
PORT=17682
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
shows 'connected 3'
SAID="$(drive billing)"
grep -q 'unknown command' <<<"$SAID" || fail "the billing command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.PlayStorePilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-play-store
shows 'connected 0'
drive 'tap-text Coin' >/dev/null
shows 'Nothing is paid.'
drive 'tap-text CANCEL' >/dev/null
shows 'updated 1 []'
drive 'tap-text Coin' >/dev/null
shows 'Nothing is paid.'
drive rotate 'wait 500' >/dev/null
shows 'Nothing is paid.'
drive 'tap-text PAY LATER' >/dev/null
shows 'updated 0 [coin pending]'
drive 'billing complete coin' >/dev/null
shows 'updated 0 [coin purchased order]'
stop
start --experimental-play-store
shows 'connected 0'
drive 'tap-text Owned' >/dev/null
shows 'owned 0 [coin purchased order]'
drive 'billing grant pro subs' >/dev/null
shows 'updated 0 [pro purchased renewing order]'
SAID="$(drive 'billing grant pro subs')"
grep -q 'already bought' <<<"$SAID" || fail "granted twice: $SAID"
stop
echo '[{"id":"pro","type":"subs","title":"Everything","price":"$2.50"}]' >"$TMP/products.json"
start --experimental-play-store --jvm "-Dapksim.play.products=$TMP/products.json" --fresh
shows 'connected 0'
drive 'tap-text Coin' >/dev/null
shows 'details 0 none'
drive 'tap-text Subscribe' >/dev/null
shows 'Everything'
drive 'tap-text BUY' >/dev/null
shows 'updated 0 [pro purchased renewing order]'
stop
echo "OK: the purchase screen, a purchase after a relaunch, one from outside, and products from a file"

start --experimental-play-store --fresh
shows 'connected 0'
drive 'update available 5 staleness=3' >/dev/null
stop
start --experimental-play-store
shows 'connected 0'
drive 'tap-text Look for update' >/dev/null
shows 'update 2 version=5 status=0 staleness=3'
drive 'tap-text Update meanwhile' >/dev/null
shows 'Nothing is installed.'
drive 'tap-text NO THANKS' >/dev/null
shows 'flow 0'
drive 'tap-text Look for update' >/dev/null
shows 'update 2 version=5'
drive 'tap-text Update meanwhile' >/dev/null
shows 'Nothing is installed.'
drive rotate 'wait 500' >/dev/null
shows 'Nothing is installed.'
drive 'tap-text UPDATE' >/dev/null
shows 'install 11'
drive rotate 'wait 500' 'tap-text Restart' >/dev/null
shows 'install 4'
drive 'update available 6 immediate' 'tap-text Look for update' >/dev/null
shows 'update 2 version=6 status=0 staleness=null priority=0 flexible=false immediate=true'
drive 'tap-text Update now' >/dev/null
shows 'before going on'
drive 'tap-text UPDATE' >/dev/null
shows 'flow -1'
SAID="$(drive update)"
grep -q 'available=none' <<<"$SAID" || fail "the update is still there: $SAID"
drive 'tap-text Review' >/dev/null
shows 'Rate this app'
drive 'tap-text SUBMIT' >/dev/null
shows 'reviewed'
SAID="$(drive review)"
grep -q 'launched=1 submitted=1' <<<"$SAID" || fail "the review is not counted: $SAID"
stop
echo "OK: an update kept, turned down, downloaded and made at once, and the review card"

start --experimental-play-store --fresh
shows 'connected 0'
drive 'tap-text Integrity' >/dev/null
shows 'token apksim-test-integrity.'
drive 'tap-text Put right' >/dev/null
shows 'Fix a problem with this device.'
drive 'tap-text NOT NOW' >/dev/null
shows 'dialog 2'
drive 'tap-text Integrity' >/dev/null
shows 'token apksim-test-integrity.'
drive 'tap-text Put right' >/dev/null
shows 'Fix a problem with this device.'
drive 'tap-text FIX' >/dev/null
shows 'dialog 3'
SAID="$(drive integrity)"
grep -q 'device=strong app=recognized license=licensed' <<<"$SAID" || fail "the device is not put right: $SAID"
drive 'integrity fail TOO_MANY_REQUESTS' 'tap-text Integrity' >/dev/null
shows 'integrity -8'
stop
echo "OK: an integrity token, its screen turned down and accepted, and an error"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-play-store --start-activities "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "play-store-pilot-check: ALL PASSED"
