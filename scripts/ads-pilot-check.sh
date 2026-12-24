#!/bin/bash
# The opt-in pilot of Google Mobile Ads, against the unmodified client of testapks/ads-fixture (a manual
# check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no ads command, and no pilot class is loaded.
#   2. With it: a banner and a click on it, a rewarded ad watched to its end, an interstitial closed, a native ad.
#   3. With another pilot only, the app starts.
#   4. AdsTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/ads-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/ads-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/ads-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/ads-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep AdsPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-ads.jar" ]] || fail "work/experimental/gms-ads.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-ads-check.XXXXXX")"
PORT=17691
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
SAID="$(drive ads)"
grep -q 'unknown command' <<<"$SAID" || fail "the ads command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.AdsPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-ads --fresh
shows 'initialized [READY]'
drive 'tap-text BANNER' >/dev/null
shows 'banner impression'
shows 'Test ad\nca-app-pub-3940256099942544/9214589741'
drive 'tap 411 1000' >/dev/null
shows 'banner clicked'
drive 'tap-text LOAD REWARDED' >/dev/null
shows 'rewarded loaded 10 coins'
drive 'tap-text SHOW REWARDED' >/dev/null
shows 'WATCH'
drive 'tap-text WATCH' >/dev/null
shows 'rewarded dismissed'
drive 'tap-text LOAD INTERSTITIAL' >/dev/null
shows 'interstitial loaded'
drive 'tap-text SHOW INTERSTITIAL' >/dev/null
shows 'CLOSE'
drive 'tap-text CLOSE' >/dev/null
shows 'interstitial dismissed'
drive 'tap-text LOAD NATIVE' >/dev/null
shows 'native listener loaded'
drive 'tap-text SHOW NATIVE' >/dev/null
shows 'native impression'
drive 'tap-text INSTALL' >/dev/null
shows 'native clicked'
stop
echo "OK: a banner, a rewarded ad, an interstitial and a native ad by hand"

# An app with ads, with another pilot but not this one: the client then finds a Play services without ads.
for other in utilities wallet wearable; do
  start --experimental-gms-$other --fresh
  shows 'BANNER'
  stop
done
echo "OK: the ads client beside another pilot"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-ads "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "ads-pilot-check: ALL PASSED"
