#!/bin/bash
# The phone's home screen behind the test app (--launcher, docs/internals/phone-home.md): icons, the list of apps, shortcuts
# and widgets, against the local runtime or a Linux image.   phone-home-check.sh APK OUTPUT [IMAGE]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
port="${PHONE_HOME_PORT:-7562}"
cp "$1" "$out/app.apk"
drive() { APKSIM_DRIVE_TRIES=900 python3 "$root/scripts/drive.py" "$port" "$@"; }
if [[ -n "${3:-}" ]]; then
  name=apksim-phone-home-$$
  platform="linux/$(docker image inspect -f '{{.Architecture}}' "$3")"
  docker run -d --name "$name" --platform "$platform" -p "127.0.0.1:$port:$port" -v "$out:/work" "$3" \
    --headless --fresh --launcher --control "$port" --control-bind 0.0.0.0 app.apk >/dev/null
  trap 'docker logs "$name" >"$out/runtime.log" 2>&1 || true; docker rm -f "$name" >/dev/null || true' EXIT
  shots=/work
else
  "${APKSIM:-$root/apksim}" --no-sandbox --headless --fresh --launcher --control "$port" "$out/app.apk" >"$out/runtime.log" 2>&1 &
  pid=$!
  trap 'if kill -0 "$pid" 2>/dev/null; then kill "$pid" || true; fi' EXIT
  shots=$out
fi
# Docker's port proxy accepts before the app listens, so wait for an answer rather than a connection.
answered=
for _ in $(seq 1 480); do
  if APKSIM_DRIVE_TRIES=1 python3 "$root/scripts/drive.py" "$port" ping 2>/dev/null | grep -q pong; then answered=1; break; fi
  sleep 0.25
done
[[ -n "$answered" ]] || { echo "phone-home-check: the app never answered on the control channel" >&2; exit 1; }

# expect WHAT TEXT CMD...: the commands' answers, which must hold TEXT.
expect() {
  local what=$1 text=$2 got
  shift 2
  got="$(drive "$@" | tee -a "$out/control.log")"
  grep -Fq -- "$text" <<<"$got" || { printf 'phone-home-check: %s: no "%s" in\n%s\n' "$what" "$text" "$got" >&2; exit 1; }
}
# shown TEXT: waits for it on the screen, and for the screen to be still.
shown() {
  local got
  got="$(drive "wait until text=$1 present 15000" 'settle 10000 300' | tee -a "$out/control.log")"
  grep -q '^wait until .* -> ok ' <<<"$got" || { printf 'phone-home-check: no "%s" on the screen\n%s\n' "$1" "$got" >&2; drive launcher widget nodes >&2; exit 1; }
}

# hold X Y: a finger that stays there.
hold() { expect "a long press at $1,$2" ok "swipe $1 $2 $1 $2 900" 'settle 10000 300'; }

rm -f "$out/control.log"
expect 'the app in front' 'launcher -> app' 'settle 10000 300' launcher
# Home stops the app and leaves its process and its task.
expect 'the home screen' 'launcher -> home' home 'settle 10000 300' launcher
expect 'the app behind it' 'MainActivity=stopped' stack
shown ComposeApp
expect 'what is on it' '{"screen":"home","apps":[{"component":"dev.apksim.composeapp/.MainActivity","label":"ComposeApp","bounds":[' 'launcher info'
expect 'Back leads nowhere from there' 'launcher -> home' back 'settle 10000 300' launcher
expect 'a tap on the icon' 'launcher -> app' 'tap-text ComposeApp' 'settle 10000 300' launcher
expect 'the same task' '=resumed' stack
expect 'a swipe up to the list of apps' 'launcher -> apps' home 'settle 10000 300' 'swipe 411 1200 411 600' 'settle 10000 300' launcher
expect 'Back from there' 'launcher -> home' back 'settle 10000 300' launcher
expect 'the list by the command' '1: dev.apksim.composeapp/.MainActivity "ComposeApp"' 'launcher list'
expect 'an app the list lacks' 'error: ' 'launcher open Nothing'
expect 'opening the first' 'launcher -> app' 'launcher open 1' 'settle 10000 300' launcher

# Shortcuts: the manifest's on a long press, with the whole stack its intents say, and one the app pins.
expect 'home again' 'launcher -> home' home 'settle 10000 300' launcher
hold 411 1640
shown 'New trip'
expect 'a tap on a shortcut' tapped 'tap-text New trip'
shown 'Opened by new'
expect 'the activity below it' 'activity -> dev.apksim.composeapp.MainActivity' back 'settle 10000 300' activity
expect 'a shortcut that is off' 'error: no shortcut off' 'launcher shortcut off'
expect 'the screen of shortcuts' opening 'open apksim://shortcuts'
shown Publish
# Two started in one go come up in that order, and the second's result goes to the one that asked, not to the first.
expect 'two screens' tapped 'tap-text Start two'
shown 'Opened by second'
expect 'the second leaves' ok back
shown 'Opened by first'
expect 'the first leaves' ok back
shown 'Answered 42'
expect 'one the app pins' tapped 'tap-text Publish' 'settle 10000 300' 'tap-text Pin' 'settle 10000 300'
expect 'it is on the home screen' 'launcher -> home' home 'settle 10000 300' launcher
shown Lisbon
expect 'a tap on it' tapped 'tap-text Lisbon'
shown 'Opened by lisbon'

expect 'one the app disables' tapped 'tap-text Disable'
expect 'it does not start' 'error: the shortcut lisbon is disabled' 'settle 10000 300' 'launcher shortcut lisbon'
expect 'nor by a tap' 'launcher -> home' home 'settle 10000 300' 'tap-text Lisbon' 'settle 10000 300' launcher

# Widgets: they are there without an activity of their own.
expect 'placing a list' 'ok 1' 'widget add .ListWidget'
shown Kyoto
expect 'it is on the home screen' 'launcher -> home' launcher
expect 'one that is configured first' 'ok 2' 'widget add CounterWidget'
shown 'Count trips'
expect 'leaving its settings' 'launcher -> home' back 'settle 10000 300' launcher
if drive widget | grep -q CounterWidget; then echo 'phone-home-check: a widget whose settings were left is still there' >&2; exit 1; fi
# Settings that go because something else is opened do not bring the home screen over it.
expect 'its settings once more' 'ok 3' 'widget add CounterWidget'
shown 'Count trips'
expect 'a shortcut instead' 'ok' home 'settle 10000 300' 'launcher shortcut new'
shown 'Opened by new'
expect 'it stays in front' 'launcher -> app' launcher
expect 'placing it again' 'ok 4' 'widget add CounterWidget 2x1 0,3'
shown 'Count trips'
expect 'its settings' tapped 'tap-text Count trips'
shown 'Trips 0'
expect 'its button' tapped 'tap-text +'
shown 'Trips 1'
expect 'a screenshot' ok "shot $shots/phone-home.png"
python3 "$root/scripts/widget-pixels.py" "$out/phone-home.png"
hold 100 580
shown Remove
expect 'removing it' tapped 'tap-text Remove' 'settle 10000 300'
if drive widget | grep -q CounterWidget; then echo 'phone-home-check: the removed widget is still there' >&2; exit 1; fi
hold 411 1100
shown 'Trip counter'
expect 'Back closes the card' 'launcher -> home' back 'settle 10000 300' launcher
if drive nodes | grep -q 'Trip counter'; then echo 'phone-home-check: Back left the card' >&2; exit 1; fi

# The app asks for a widget: the home screen asks the user, and the app is in front again.
expect 'the screen that pins' opening 'open apksim://pin-widget'
shown 'Pinning supported: true'
expect 'asking' tapped 'tap-text Pin the list'
shown 'Add to home screen?'
# It is asked again on a screen that is drawn anew, and Home is a no.
expect 'turning the screen' ok 'rotate landscape' 'settle 10000 300' 'rotate portrait'
shown 'Add to home screen?'
expect 'Home' 'launcher -> home' 'key HOME' 'settle 10000 300' launcher
if drive widget | grep -q 'asks to pin'; then echo 'phone-home-check: Home left the request open' >&2; exit 1; fi
expect 'back to the app' 'launcher -> app' 'launcher open 1' 'settle 10000 300' launcher
expect 'asking again' tapped 'tap-text Pin the list'
shown 'Add to home screen?'
expect 'saying yes' 'launcher -> app' 'tap-text Add' 'settle 10000 300' launcher
shown 'Pinned: .ListWidget'
# One with settings: the app is back after them, left or saved.
for answer in back 'tap-text Count trips'; do
  expect 'asking for one with settings' tapped 'tap-text Pin the counter'
  shown 'Add to home screen?'
  expect 'saying yes to it' tapped 'tap-text Add'
  shown 'Count trips'
  expect "the app after its settings ($answer)" 'launcher -> app' "$answer" 'settle 10000 300' launcher
  shown 'Pin the counter'
done
# Its settings once more, from the home screen, lead back there.
id="$(drive widget | grep -Eo '[0-9]+ [^ ]*CounterWidget' | cut -d' ' -f1)"
expect 'its settings from the home screen' ok home 'settle 10000 300' "widget configure $id"
shown 'Count trips'
expect 'and back there' 'launcher -> home' 'tap-text Count trips' 'settle 10000 300' launcher

# Restarted and turned, with the widgets still there.
expect 'a restart' ok restart 'settle 10000 300'
expect 'a turned screen' 'launcher -> home' home 'rotate landscape' 'settle 10000 300' launcher
shown Kyoto
expect 'a tap there' 'launcher -> app' 'tap-text ComposeApp' 'settle 10000 300' launcher
if grep -q 'app crashed' "$out/control.log" "$out/runtime.log"; then echo "phone-home-check: the app crashed: $out" >&2; exit 1; fi
drive quit >/dev/null
echo "phone-home-check: ok ($out/phone-home.png)"
