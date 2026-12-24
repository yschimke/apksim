#!/bin/bash
# The opt-in pilot of Google Home (Matter and Thread), against the unmodified clients of testapks/home-fixture (a
# manual check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no matter or thread command, and no pilot class is loaded.
#   2. With it: a device added by hand, one the app adds itself, one shared, and a Thread network shown to the app.
#   3. HomeTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/home-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/home-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/home-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/home-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep HomePilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-home.jar" ]] || fail "work/experimental/gms-home.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-home-check.XXXXXX")"
PORT=17696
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
shows 'ADD DEVICE'
SAID="$(drive matter)"
grep -q 'unknown command' <<<"$SAID" || fail "the matter command is there without the flag: $SAID"
SAID="$(drive thread)"
grep -q 'unknown command' <<<"$SAID" || fail "the thread command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.HomePilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-home --fresh
shows 'ADD DEVICE'
drive 'tap-text ADD DEVICE' >/dev/null
shows 'Lamp'
drive 'wait 1000' 'tap-text CANCEL' >/dev/null
shows 'not added 16'
drive 'matter next vendor=0xFFF2 product=0x8001 type=0x10a room=Hall Plug' 'tap-text ADD DEVICE' >/dev/null
shows 'Plug'
drive 'wait 1000' 'tap-text ADD' >/dev/null
shows 'added Plug 65522 32769 266 in Hall token null'
drive 'matter screen ok' 'tap-text ADD TO MY HOME' >/dev/null
shows 'token token-1'
drive 'tap-text SHARE DEVICE' >/dev/null
shows 'shared -1'
SAID="$(drive matter)"
grep -qF 'shared=[Lamp]' <<<"$SAID" || fail "what the command says: $SAID"
drive 'tap-text THREAD NETWORK' >/dev/null
shows 'none'
drive 'thread new HomeNet' 'tap-text THREAD NETWORK' >/dev/null
shows 'HomeNet'
drive 'wait 1000' 'tap-text ALLOW' >/dev/null
shows 'network HomeNet'
stop
echo "OK: added, shared and a network shown by hand"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-home "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "home-pilot-check: ALL PASSED"
