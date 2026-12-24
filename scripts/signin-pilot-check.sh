#!/bin/bash
# The opt-in Google sign-in pilot, against the unmodified clients of testapks/signin-fixture (a manual check, like
# fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: signing in fails, there is no `google` command, and no pilot class is loaded.
#   2. With it: GoogleSignIn with the second of two accounts, which silentSignIn still has after a relaunch, chosen
#      after a rotation; a cancelled One Tap; Credential Manager; a passkey, also after a relaunch; a restore key taken to an
#      app without data; accounts added and chosen by the
#      `google` command; and no account at all.
#   3. SignInTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/signin-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/signin-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/signin-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/signin-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep SignInPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-signin.jar" ]] || fail "work/experimental/gms-signin.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-signin-check.XXXXXX")"
PORT=17681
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

ACCOUNTS=(--jvm "-Dapksim.google.accounts=ada.lovelace@example.com grace@example.com")

start --fresh --jvm "-Xlog:class+load"
shows 'Legacy'
drive 'tap-text One Tap' >/dev/null
shows 'failed '
SAID="$(drive google 2>&1 || true)"
grep -q 'unknown command' <<<"$SAID" || fail "the google command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.SignInPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-signin "${ACCOUNTS[@]}"
shows 'Legacy'
drive 'tap-text Legacy' >/dev/null
shows 'ada.lovelace@example.com'
drive rotate 'wait 1000' >/dev/null
shows 'Choose an account'
drive 'tap-text Grace' >/dev/null
shows 'legacy grace@example.com Grace id=true code=true aud=fixture.apps.googleusercontent.com'
stop
start --experimental-gms-signin "${ACCOUNTS[@]}"
shows 'Silent'
drive 'tap-text Silent' >/dev/null
shows 'legacy grace@example.com'
drive 'tap-text One Tap' >/dev/null
shows 'Choose an account'
drive 'tap-text CANCEL' >/dev/null
shows 'failed 16'
drive 'tap-text Credential button' >/dev/null
shows 'Choose an account'
drive 'tap-text Ada Lovelace' >/dev/null
shows 'credential ada.lovelace@example.com Ada Lovelace aud=fixture.apps.googleusercontent.com nonce=n3'
drive 'tap-text Create passkey' >/dev/null
shows 'Create a passkey for'
drive 'tap-text CREATE' >/dev/null
shows 'registered {'
stop
start --experimental-gms-signin "${ACCOUNTS[@]}"
shows 'Use passkey'
drive 'tap-text Use passkey' >/dev/null
shows 'Passkey'
drive 'tap-text Passkey' >/dev/null
shows 'signed {'
drive 'tap-text Leave restore key' >/dev/null
shows 'left {'
KEY="$(drive 'google restore-key export' | grep -oE '[A-Za-z0-9_-]{100,}')" || fail "no restore key"
stop
start --fresh --experimental-gms-signin "${ACCOUNTS[@]}" --jvm "-Dapksim.google.restoreKey=$KEY"
shows 'Restore'
drive 'tap-text Restore' >/dev/null
shows 'restored {'
stop
start --fresh --experimental-gms-signin
shows 'Legacy'
drive 'google accounts ada.lovelace@example.com grace@example.com' 'google choose grace@example.com' 'tap-text Legacy' >/dev/null
shows 'legacy grace@example.com'
drive google | grep -qF 'accounts=[ada.lovelace@example.com, grace@example.com] choose=grace@example.com signed-in=grace@example.com' \
  || fail "google: $(drive google)"
drive 'google choose cancel' 'tap-text One Tap' >/dev/null
shows 'failed 16'
drive 'google choose nobody' | grep -q usage || fail "google choose takes any word"
stop
echo "OK: the google command"
start --experimental-gms-signin --jvm -Dapksim.google.accounts=none
shows 'Legacy'
drive 'tap-text Credential button' >/dev/null
shows 'failed NoCredentialException'
drive 'tap-text Legacy' >/dev/null
shows 'failed 12501'  # SIGN_IN_CANCELLED
stop
echo "OK: the chooser, the account after a relaunch, a cancel, and no account"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-signin "${ACCOUNTS[@]}" "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "SignInTest"; }

echo "signin-pilot-check: ALL PASSED"
