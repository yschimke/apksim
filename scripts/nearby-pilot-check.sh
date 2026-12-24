#!/bin/bash
# The opt-in pilot of Nearby Connections, against the unmodified clients of testapks/nearby-fixture (a
# manual check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no nearby command, and no pilot class is loaded.
#   2. With it: a phone found, connected to and written to, one that asks the app, and a refusal without a permission.
#   3. ConnectionsTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/nearby-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/nearby-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/nearby-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/nearby-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep NearbyPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-nearby.jar" ]] || fail "work/experimental/gms-nearby.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-nearby-check.XXXXXX")"
PORT=17695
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
shows 'DISCOVER'
SAID="$(drive nearby)"
grep -q 'unknown command' <<<"$SAID" || fail "the nearby command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.NearbyPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-nearby --fresh
shows 'DISCOVER'
drive 'tap-text DISCOVER' >/dev/null
shows 'discover 8029'
for p in NEARBY_WIFI_DEVICES BLUETOOTH_SCAN BLUETOOTH_ADVERTISE ACCESS_COARSE_LOCATION ACCESS_FINE_LOCATION; do drive "permission grant android.permission.$p" >/dev/null; done
drive 'nearby add Alice' 'tap-text DISCOVER' >/dev/null
shows 'found Alice dev.apksim.nearby'
drive 'tap-text CONNECT' >/dev/null
shows 'result 0'
drive 'tap-text SEND' >/dev/null
shows 'transfer 1 5/5'
SAID="$(drive nearby)"
grep -qF '"Alice" connected' <<<"$SAID" || fail "Alice is not connected: $SAID"
grep -qF 'sent=[Alice bytes "hello"]' <<<"$SAID" || fail "what the command says: $SAID"
drive 'nearby send Alice good day' >/dev/null
shows 'payload 1 good day'
drive 'tap-text ADVERTISE' >/dev/null
shows 'advertise 0'
drive 'nearby add Bob' 'nearby connect Bob' >/dev/null
shows 'asked by Bob'
drive 'nearby disconnect Alice' >/dev/null
shows 'disconnected'
drive 'tap-text STOP' >/dev/null
SAID="$(drive nearby)"
grep -qF 'advertising=none discovering=none' <<<"$SAID" || fail "the app has not stopped: $SAID"
stop
echo "OK: found, connected, written to and asked by hand"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-nearby "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "nearby-pilot-check: ALL PASSED"
