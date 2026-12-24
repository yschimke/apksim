#!/bin/bash
# The opt-in pilot of Google Cast, against the unmodified clients of testapks/cast-fixture (a
# manual check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no cast command, and no pilot class is loaded.
#   2. With it: the Cast button's list, a film loaded and paused, its notification, and the dialog that ends it.
#   3. CastTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/cast-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/cast-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/cast-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/cast-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep CastPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-cast.jar" ]] || fail "work/experimental/gms-cast.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-cast-check.XXXXXX")"
PORT=17694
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
shows 'no Cast here'
SAID="$(drive cast)"
grep -q 'unknown command' <<<"$SAID" || fail "the cast command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.CastPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-cast --fresh
shows 'Cast. Disconnected'
shows 'state 2'
drive 'permission grant android.permission.POST_NOTIFICATIONS' 'tap 60 96' >/dev/null
shows 'Living Room TV'
sleep 1  # the dialog comes up
drive 'tap-text Living Room TV' >/dev/null
shows 'Cast. Connected'
drive 'tap-text LOAD' >/dev/null
shows 'playing One'
grep -qF 'One — Casting to Living Room TV' <<<"$(drive notifications)" || fail "no notification: $(drive notifications)"
drive 'tap-text PAUSE' >/dev/null
shows 'paused One'
drive 'cast play' >/dev/null
shows 'playing One'
SAID="$(drive cast)"
grep -qF 'session=connected on="Living Room TV" app=CC1AD845 volume=50 media=playing' <<<"$SAID" || fail "what the command says: $SAID"
drive 'tap 60 96' >/dev/null
shows 'STOP CASTING'
sleep 1
drive 'tap-text STOP CASTING' >/dev/null
shows 'ended 0'
SAID="$(drive cast)"
grep -qF 'session=none' <<<"$SAID" || fail "the session is still there: $SAID"
stop
echo "OK: a receiver chosen, a film played and stopped by hand"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-cast "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "cast-pilot-check: ALL PASSED"
