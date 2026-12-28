#!/bin/bash
# The test app's home screen widgets, placed and used through the `widget` command (docs/internals/app-widgets.md),
# against the local runtime or a Linux image.   widget-check.sh APK OUTPUT [IMAGE]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
port="${WIDGET_PORT:-7561}"
cp "$1" "$out/app.apk"
drive() { APKSIM_DRIVE_TRIES=900 python3 "$root/scripts/drive.py" "$port" "$@"; }
if [[ -n "${3:-}" ]]; then
  name=apksim-widget-$$
  platform="linux/$(docker image inspect -f '{{.Architecture}}' "$3")"
  docker run -d --name "$name" --platform "$platform" -p "127.0.0.1:$port:$port" -v "$out:/work" "$3" \
    --headless --fresh --control "$port" --control-bind 0.0.0.0 app.apk >/dev/null
  trap 'docker logs "$name" >"$out/runtime.log" 2>&1 || true; docker rm -f "$name" >/dev/null || true' EXIT
  shots=/work
else
  "${APKSIM:-$root/apksim}" --no-sandbox --headless --fresh --control "$port" "$out/app.apk" >"$out/runtime.log" 2>&1 &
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
[[ -n "$answered" ]] || { echo "widget-check: the app never answered on the control channel" >&2; exit 1; }

# expect WHAT TEXT CMD...: the commands' answers, which must hold TEXT.
expect() {
  local what=$1 text=$2 got
  shift 2
  got="$(drive "$@" | tee -a "$out/control.log")"
  grep -Fq -- "$text" <<<"$got" || { printf 'widget-check: %s: no "%s" in\n%s\n' "$what" "$text" "$got" >&2; exit 1; }
}
# shown TEXT: waits for it on the screen, and for the screen to be still.
shown() {
  local got
  got="$(drive "wait until text=$1 present 15000" 'settle 10000 300' | tee -a "$out/control.log")"
  grep -q '^wait until .* -> ok ' <<<"$got" || { printf 'widget-check: no "%s" on the screen\n%s\n' "$1" "$got" >&2; drive widget nodes >&2; exit 1; }
}

rm -f "$out/control.log"
expect 'the widgets in the manifest' '.CounterWidget 2x1 "Trip counter"' 'widget list'
expect 'before any widget' 'no widgets' widget
expect 'a widget the app lacks' 'error: no widget Nothing' 'widget add Nothing'

# A list: its rows are from the app's RemoteViewsService, and a tap on one says which.
expect 'placing a list' 'ok 1' 'widget add .ListWidget'
shown Kyoto
expect 'the list as JSON' '"state":"placed","cellX":0,"cellY":0,"spanX":3,"spanY":2,"widthDp":232,"heightDp":152' 'widget info'
expect 'a tap on a row' tapped 'tap-text Oslo'
shown 'Row Oslo'
expect 'back to the widgets' ok back
shown Kyoto

# One with a configure activity: left, the widget is not placed; answered, it is, and it counts.
expect 'placing one that is configured first' 'ok 2' 'widget add CounterWidget'
expect 'another while its settings are open' 'error: the settings of widget 2 are open' 'widget add .ListWidget'
shown 'Widget settings'
expect 'leaving its settings' ok back
shown Kyoto
expect 'the widget is dropped' '.ListWidget 3x2 at 0,0' widget
if drive widget | grep -q CounterWidget; then echo 'widget-check: a widget whose settings were left is still there' >&2; exit 1; fi
expect 'placing it again' 'ok 3' 'widget add CounterWidget 2x1 0,3'
shown 'Count trips'
expect 'its settings' tapped 'tap-text Count trips'
shown 'Trips 0'
expect 'its button' tapped 'tap-text +'
shown 'Trips 1'
expect 'a size it does not take' 'error: .CounterWidget cannot be 2x2: it goes from 1x1 to anyx1' 'widget resize 3 2x2'
expect 'a new size' ok 'widget resize 3 4x1'
shown '312 dp wide'
expect 'a taken place' 'error: no room for 4x1 at 0,1' 'widget move 3 0,1'
expect 'a screenshot' ok "shot $shots/widgets.png"
python3 "$root/scripts/widget-pixels.py" "$out/widgets.png"

# The widget opens the app, and the app asks for a widget.
expect 'a tap that opens the app' tapped 'tap-text Trips 1'
shown 'Where to next?'
expect 'the screen that pins' opening 'open apksim://pin-widget'
shown 'Pinning supported: true'
expect 'asking' tapped 'tap-text Pin the list'
shown 'Add to home screen?'
expect 'the request' 'asks to pin' widget
expect 'saying yes' 'ok 4' 'widget pin accept'
expect 'the pinned one' '4 dev.apksim.composeapp/.ListWidget 3x2 at' 'settle' widget
expect 'back to the app' ok back
shown 'Pinned: .ListWidget'
expect 'removing' ok 'widget remove 4'
if grep -q 'app crashed' "$out/control.log" "$out/runtime.log"; then echo "widget-check: the app crashed: $out" >&2; exit 1; fi
echo "widget-check: ok ($out/widgets.png)"
