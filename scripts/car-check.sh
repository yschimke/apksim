#!/bin/bash
# The car fixture's templates (testapks/composeapp/car), shown and used through the `car` command's host
# (docs/internals/car-apps.md), against the local runtime or a Linux image.   car-check.sh APK OUTPUT [IMAGE]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
port="${CAR_PORT:-7571}"
cp "$1" "$out/app.apk"
drive() { APKSIM_DRIVE_TRIES=900 python3 "$root/scripts/drive.py" "$port" "$@"; }
if [[ -n "${3:-}" ]]; then
  name=apksim-car-$$
  platform="linux/$(docker image inspect -f '{{.Architecture}}' "$3")"
  docker run -d --name "$name" --platform "$platform" -p "127.0.0.1:$port:$port" -v "$out:/work" "$3" \
    --headless --fresh --device auto --no-activity --control "$port" --control-bind 0.0.0.0 app.apk >/dev/null
  trap 'docker logs "$name" >"$out/runtime.log" 2>&1 || true; docker rm -f "$name" >/dev/null || true' EXIT
  shots=/work
else
  "${APKSIM:-$root/apksim}" --no-sandbox --headless --fresh --device auto --no-activity --control "$port" "$out/app.apk" >"$out/runtime.log" 2>&1 &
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
[[ -n "$answered" ]] || { echo "car-check: the app never answered on the control channel" >&2; exit 1; }

# expect WHAT TEXT CMD...: the commands' answers, which must hold TEXT.
expect() {
  local what=$1 text=$2 got
  shift 2
  got="$(drive "$@" | tee -a "$out/control.log")"
  grep -Fq -- "$text" <<<"$got" || { printf 'car-check: %s: no "%s" in\n%s\n' "$what" "$text" "$got" >&2; exit 1; }
}
# shown TEXT: waits for it on the screen, and for the screen to be still.
shown() {
  local got
  got="$(drive "wait until text=$1 present 15000" 'settle 10000 300' | tee -a "$out/control.log")"
  grep -q '^wait until .* -> ok ' <<<"$got" || { printf 'car-check: no "%s" on the screen\n%s\n' "$1" "$got" >&2; drive car nodes >&2; exit 1; }
}

rm -f "$out/control.log"
expect 'before any screen' 'no car screen' 'logcat on' car
expect 'its service' 'car: dev.apksim.car/.FixtureCarService' 'car list'
expect 'a service it lacks' 'error: no car app Nothing' 'car show Nothing'
expect 'the start' ok 'car show'
shown 'Templates, lists of 6'
expect 'startCarApp to itself' tapped 'tap-text Again'
shown 'Opened with itself'

# The app's own map, on the host's surface: drawn, tapped, and dragged once it is in pan mode.
expect 'navigation' tapped 'tap-text Navigation'
shown 'Harbour Road'
expect 'the guidance' 'text="300 m"' nodes
expect 'the trip' '1 hr 15 min · 12.4 km · ' nodes
expect 'the map is the app'"'"'s' '"template":"NavigationTemplate","drawsMap":true' 'car info'
expect 'a tap on the map' ok 'tap 1300 900' 'swipe 1300 900 1100 900 300'
expect 'pan mode' tapped 'tap-text Pan'
shown 'Panning true'
expect 'a drag' ok 'swipe 1300 700 1100 700 300' 'settle 5000 300' "shot $shots/navigation.png"
expect 'the end of it' tapped 'tap-text Stop'
shown 'Templates, lists of 6'

expect 'a map beside a list' tapped 'tap-text Map and list'
shown 'Old harbour'
expect 'the host'"'"'s text for the spans' 'text="5.0 km away, 10 min"' nodes "shot $shots/map.png"
expect 'startCarApp to navigation' tapped 'tap-text Old harbour'
shown 'The car'"'"'s own app opens here.'
expect 'and back' ok back
shown Chargers
expect 'back to the menu' ok 'car back'

expect 'search' tapped 'tap-text Search'
shown 'Nothing found'
expect 'typing' ok 'tap-text Towns' 'type os'
shown Osaka
expect 'and more, in the same field' ok 'type l'
shown Oslo
expect 'enter' ok 'key ENTER'
shown 'Searched for osl'
expect 'back to the towns' ok 'key DEL'
shown Osaka
expect 'another search screen' tapped 'tap-text Osaka'
shown 'Nothing found'
expect 'its own empty field' ok 'tap-text Towns' 'type li'
shown Lisbon
expect 'back to the first' ok 'car back'
shown Osaka
expect 'the menu' ok 'car back'

expect 'tabs' tapped 'tap-text Tabs'
shown 'What is near'
expect 'the other tab' tapped 'tap-text Kept'
shown 'Two of them'
expect 'the menu' ok 'car back'

expect 'sign-in' tapped 'tap-text Sign in'
shown 'The code is 1234'
expect 'a wrong code' ok 'tap-text Code' 'type 1' 'key ENTER'
shown 'Not the code'
expect 'the menu' ok 'car back'

expect 'an alert' tapped 'tap-text Alert'
shown Ask
expect 'asking' tapped 'tap-text Ask'
shown 'Traffic ahead'
expect 'the alert as status' 'alert "Traffic ahead"' car "shot $shots/alert.png"
expect 'its answer' tapped 'tap-text Take it'
shown Taken
expect 'the menu' ok 'car back'

expect 'sections' tapped 'tap-text Sections'
shown Coffee
shown 'Nothing planned'
expect 'the menu' ok 'car back'

expect 'leaving the car' ok 'car finish'
expect 'nothing is left' 'no car screen' 'settle 5000 300' car
expect 'again' ok 'car show'
shown 'Templates, lists of 6'
# A new process brings the car's screen back, with its service.
id="$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
drive "kill-restore $id" >>"$out/control.log" 2>&1 || true
for _ in $(seq 1 240); do
  if APKSIM_DRIVE_TRIES=1 python3 "$root/scripts/drive.py" "$port" 'kill-restore status' 2>/dev/null | grep -q "$id"; then break; fi
  sleep 0.25
done
expect 'the restored process' "$id" 'kill-restore status'
shown 'Templates, lists of 6'
expect 'its status' 'FixtureCarService ListTemplate "Templates, lists of 6"' car
# A screen that throws ends the app, as on a device; the host has said which call it was.
drive 'tap-text Broken' >>"$out/control.log" 2>&1 || true
for _ in $(seq 1 60); do
  [[ -z "${3:-}" ]] || docker logs "$name" >"$out/runtime.log" 2>&1 || true
  grep -q 'the app crashed' "$out/runtime.log" && break
  sleep 0.25
done
for line in 'the car connected, properties []' 'navigation: surface 1920x1080 at 160 dpi' 'navigation: click' 'navigation: scroll' 'navigation: surface gone' 'alert dismissed' \
    'java.lang.IllegalStateException: no template today'; do
  grep -Fq -- "$line" "$out/runtime.log" || { echo "car-check: not in the app's log: $line" >&2; exit 1; }
done
# The app's map is on the screen: its ground, and its road at the middle of what the guidance leaves uncovered.
python3 - "$out/navigation.png" "$out/map.png" <<'PY'
import struct, sys, zlib
def pixel(path, x, y):
  data = open(path, 'rb').read()
  width, height, depth, kind = struct.unpack('>IIBB', data[16:26])
  bytes_per = {2: 3, 6: 4}[kind]
  at, body = 8, b''
  while at < len(data):
    size, name = struct.unpack('>I4s', data[at:at + 8])
    if name == b'IDAT': body += data[at + 8:at + 8 + size]
    at += size + 12
  raw, stride, line = zlib.decompress(body), width * bytes_per, bytearray(width * bytes_per)
  for row in range(y + 1):
    start = row * (stride + 1)
    how, now = raw[start], bytearray(raw[start + 1:start + 1 + stride])
    for i in range(stride):
      left = now[i - bytes_per] if i >= bytes_per else 0
      up, corner = line[i], line[i - bytes_per] if i >= bytes_per else 0
      if how == 1: add = left
      elif how == 2: add = up
      elif how == 3: add = (left + up) // 2
      elif how == 4:
        p = left + up - corner
        add = min((abs(p - left), 0, left), (abs(p - up), 1, up), (abs(p - corner), 2, corner))[2]
      else: add = 0
      now[i] = (now[i] + add) & 255
    line = now
  return tuple(line[x * bytes_per:x * bytes_per + 3])
for path in sys.argv[1:]:
  got = pixel(path, 1600, 200)
  if max(abs(a - b) for a, b in zip(got, (0x20, 0x40, 0x30))) > 3: sys.exit(f'car-check: the app\'s map is not in {path}: {got} at 1600,200')
PY
echo "car-check: ok ($out/navigation.png)"
