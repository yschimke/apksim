#!/bin/bash
# Renderers that a plugin brings (docs/internals/plugins.md "Renderers"): the fixture's tiles and widget drawn by a view of the plugin's
# and by classes from an APK it loads, and a face in the Watch Face Format drawn by another package's runtime.
# renderer-plugin-check.sh WEAR.apk WATCHFACE.apk FORMATFACE.apk OUTPUT [IMAGE]   Needs scripts/build-tile-host.sh first, or WEAR_TILE_HOST=FILE.
# With IMAGE the plugin is compiled here, against the image's runtime, and all else runs in it.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
ROOT="$root"
image="${5:-}"
# A GitHub runner's JAVA_HOME is older than the runtime's classes.
if [[ -n "$image" ]]; then export APKSIM_JDK="${APKSIM_JDK:-${JAVA_HOME_25_X64:-${JAVA_HOME_25_ARM64:-}}}"; fi
source "$root/scripts/jdk.sh"
out="$(mkdir -p "$4" && cd "$4" && pwd)"
port="${WEAR_PORT:-7553}"
host="${WEAR_TILE_HOST:-$root/work/runtime/wear-tile-host.apk}"
[[ -f "$host" ]] || { echo "renderer-plugin-check: no tile host at $host" >&2; exit 1; }
rm -rf "$out/classes" "$out/control.log"
cp "$1" "$out/wear.apk"
cp "$2" "$out/runtime.apk"
cp "$3" "$out/face.apk"
built="$root"
if [[ -n "$image" ]]; then
  built="$out/image"
  rm -rf "$built"
  mkdir -p "$built/work/runtime"
  id="$(docker create "$image")"
  docker cp -q "$id:/opt/apksim/work/apksim.jar" "$built/work/"
  docker cp -q "$id:/opt/apksim/work/runtime/lib" "$built/work/runtime/"
  docker cp -q "$id:/opt/apksim/work/runtime/android-all-flat.jar" "$built/work/runtime/"
  docker rm "$id" >/dev/null
fi
sandbox=("$built"/work/runtime/lib/sandbox-*.jar)
mkdir -p "$out/classes/META-INF"
"$JDK/bin/javac" --release 22 -cp "$built/work/apksim.jar:$built/work/runtime/android-all-flat.jar:${sandbox[0]}" \
  -d "$out/classes" "$root/scripts/renderer-plugin/Renderers.java"
printf 'api=1\nid=renderers\nclass=check.Renderers\n' >"$out/classes/META-INF/apksim-plugin.properties"
"$JDK/bin/jar" cf "$out/renderers.jar" -C "$out/classes" .
cp "$host" "$out/plugin-tiles.apk"  # writable, as a user's file is
rm -f "$out/host.apk"  # apksim's own, which comes later
in="$out"
if [[ -n "$image" ]]; then in=/work; fi
args=(--headless --device watch --no-activity --permissions grant --control "$port" --plugin "$in/renderers.jar"
  --jvm "-Dapksim.tileHost=$in/host.apk" --jvm "-Dcheck.tiles=$in/plugin-tiles.apk" --jvm "-Dcheck.runtime=$in/runtime.apk")
if [[ -n "$image" ]]; then
  name=apksim-renderer-plugin-$$
  docker run -d --name "$name" -p "127.0.0.1:$port:$port" -v "$out:/work" "$image" --control-bind 0.0.0.0 "${args[@]}" wear.apk >/dev/null
  trap 'docker rm -f "$name" >/dev/null || true' EXIT
  docker logs -f "$name" >"$out/runtime.log" 2>&1 &
else
  "$root/apksim" --no-defaults "${args[@]}" "$out/wear.apk" >"$out/runtime.log" 2>&1 &
  pid=$!
  trap 'if kill -0 "$pid" 2>/dev/null; then kill "$pid" || true; fi' EXIT
fi
# Docker's port proxy accepts before the app listens, so wait for an answer rather than a connection.
answered=
for _ in $(seq 1 480); do
  [[ -n "$image" ]] || kill -0 "$pid" 2>/dev/null || break  # it has ended
  if APKSIM_DRIVE_TRIES=1 python3 "$root/scripts/drive.py" "$port" ping 2>/dev/null | grep -q pong; then answered=1; break; fi
  sleep 0.25
done
[[ -n "$answered" ]] || { tail -20 "$out/runtime.log" >&2; echo "renderer-plugin-check: the app never answered on the control channel" >&2; exit 1; }
drive() { APKSIM_DRIVE_TRIES=900 python3 "$root/scripts/drive.py" "$port" "$@"; }
# expect WHAT TEXT CMD...: the commands' answers, which must hold TEXT.
expect() {
  local what=$1 text=$2 got
  shift 2
  got="$(drive "$@" | tee -a "$out/control.log")"
  grep -Fq -- "$text" <<<"$got" || { printf 'renderer-plugin-check: %s: no "%s" in\n%s\n' "$what" "$text" "$got" >&2; tail -30 "$out/runtime.log" >&2; exit 1; }
}
shown() {
  expect "'$1' on the screen" '-> ok ' "wait until textContains=$1 present 15000"
  drive 'settle 10000 300' >>"$out/control.log"
}

expect 'a view of its own' '-> ok' 'tile show ClockTile'
shown 'Drawn by a plugin'
expect 'its calls' '.ClockTile shown id=1 widget=false ae' tile
expect 'a refresh' 'aer' 'tile refresh' tile
expect 'classes from its APK' '-> ok' 'tile show CounterTile'
shown 'Count 0 on round'
expect 'who drew it' '.CounterTile plugin shown requests=1 renders=1' tile
grep -Fq 'renderer: id=1 widget=false aerlc' "$out/runtime.log" || { echo 'renderer-plugin-check: the first tile was not left and closed' >&2; exit 1; }
expect 'a click' '-> tapped' 'tap-text Add'
shown 'Count 1 on round'
expect 'a renderer that throws' '-> ok' 'tile show BrokenTile'
shown 'Tile error: its renderer failed'
expect 'why' 'AssertionError: no such luck' tile
expect 'a tile it leaves to apksim' '-> ok' 'tile show DeepTile'
shown 'Tile error: no tile host at'
echo "not an APK" >"$out/host.apk"
expect 'one that is no APK' '-> ok' 'tile show DeepTile'
shown 'Tile error: the tile host does not work'
cp "$host" "$out/host.apk"
expect 'the same, drawn by apksim' '-> ok' 'tile show DeepTile'
shown 'Layout depth exceeds maximum allowed depth'
expect 'a widget' '-> ok' 'tile show CounterWidgetService small'
shown 'Type 2 187x72'
expect 'what its app sends' '-> tapped' 'tap-text Tap'
shown 'Taps 1'
expect 'a tile that is not on the screen' '-> ok' 'tile remove ClockTile' 'wait 500'
grep -Fq 'renderer: id=1 widget=false x' "$out/runtime.log" || { echo 'renderer-plugin-check: the tile was not removed' >&2; exit 1; }
expect "another package's runtime" '-> ok dev.apksim.formatface' "watchface show $in/face.apk"
ok=
for _ in $(seq 1 30); do
  drive "shot $in/face.png" >>"$out/control.log"
  if python3 "$root/scripts/wear-watch-face-pixels.py" "$out/face.png" 000040 00FFFF 2>"$out/pixels.log"; then ok=1; break; fi
  sleep 0.5
done
[[ -n "$ok" ]] || { cat "$out/pixels.log" >&2; exit 1; }
[[ -z "$image" ]] || rm -rf "$built"
drive quit >/dev/null
echo "A plugin's renderers drew the fixture's tiles, widget and face; what it left was apksim's"
