#!/bin/bash
# The opt-in Firebase Cloud Messaging pilot and the `push` command, against the unmodified firebase-messaging client of
# testapks/messaging-fixture (a manual check, like fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: the app gets no token, a message still arrives, and no pilot class is loaded.
#   2. With it: a token, a data message, a notification shown only while the app is behind the home screen, and the same
#      token after a relaunch.
#   3. PushMessagesTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/messaging-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/messaging-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/messaging-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/messaging-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }
has() { grep -qF -- "$1" <<<"$SAID" || fail "no '$1' in: $SAID"; }
hasnot() { ! grep -qF -- "$1" <<<"$SAID" || fail "'$1' in: $SAID"; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep MessagingPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-messaging.jar" ]] || fail "work/experimental/gms-messaging.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-messaging-check.XXXXXX")"
PORT=17680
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
  "$ROOT/apksim" --headless --control "$PORT" --permissions grant "$@" "$APK" >"$TMP/log" 2>&1 &
  PID=$!
  for _ in $(seq 1 120); do
    python3 "$ROOT/scripts/ctl.py" "@$PORT" ping >/dev/null 2>&1 && return 0
    sleep 0.25
  done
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
SAID="$(drive 'push token')"; has "none"
drive 'push {"data":{"a":"no pilot"}}' >/dev/null
shows 'MESSAGE {a=no pilot}'
stop
grep -q 'dev\.apksim\.MessagingPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: without the flag no token, and push works"

start --experimental-gms-messaging
shows 'TOKEN '
TOKEN="$(drive 'push token' | sed 's/.*-> //')"
has "$TOKEN"
drive 'push {"message":{"data":{"a":"hello world"},"android":{"priority":"high"}}}' >/dev/null
shows 'MESSAGE {a=hello world}'
SAID="$(drive 'push {"notification":{"title":"In front"},"data":{"b":"1"}}' 'wait 500' notifications)"
hasnot '— '; hasnot ': In front'
shows 'MESSAGE {b=1}'
drive home 'push {"notification":{"title":"Behind","body":"home"}}' >/dev/null
for _ in $(seq 1 20); do SAID="$(drive notifications)"; grep -q Behind <<<"$SAID" && break; sleep 0.25; done
has 'Behind'
stop
start --experimental-gms-messaging
shows "TOKEN $TOKEN"
stop
echo "OK: token, messages, a notification behind the home screen, and the token after a relaunch"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-messaging --permissions grant "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "PushMessagesTest"; }

echo "messaging-pilot-check: ALL PASSED"
