#!/bin/bash
# The opt-in Google Maps pilot, against the unmodified maps client of testapks/maps-fixture (a manual check, like
# fused-location-pilot-check.sh):
#   0. The pilot is outside work/apksim.jar.
#   1. Without the flag: no map, and no pilot class is loaded.
#   2. With it: markers and buttons by name, an info window, the camera after a rotation, and tiles from a server.
#   3. MapsTest under --instrument.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK"

OUT="$ROOT/testapks/maps-fixture/build/outputs/apk"
APK="${1:-$OUT/debug/maps-fixture-debug.apk}"
TEST_APK="${2:-$OUT/androidTest/debug/maps-fixture-debug-androidTest.apk}"
if [[ ! -f "$APK" || ! -f "$TEST_APK" ]]; then
  (cd "$ROOT" && testapks/composeapp/gradlew -p testapks/maps-fixture assembleDebug assembleDebugAndroidTest --no-daemon --console=plain)
fi

fail() { echo "FAIL: $*" >&2; exit 1; }

unzip -Z1 "$ROOT/work/apksim.jar" | grep MapsPilot && fail "the pilot is inside work/apksim.jar"
[[ -f "$ROOT/work/experimental/gms-maps.jar" ]] || fail "work/experimental/gms-maps.jar missing"
echo "OK: the pilot is outside the runtime's jar"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-maps-check.XXXXXX")"
PORT=17686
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
SAID="$(drive 'wait 1500' map)"
grep -q 'unknown command' <<<"$SAID" || fail "the map command is there without the flag: $SAID"
stop
grep -q 'dev\.apksim\.MapsPilot' "$TMP/log" && fail "the pilot was loaded without its flag"
echo "OK: nothing without the flag"

start --experimental-gms-maps --fresh
shows 'loaded'
shows 'desc="Tower. Of London."'
drive 'tap-text Tower. Of London.' >/dev/null
shows 'idle 51.506,-0.075 z12.0'
SAID="$(drive 'wait 500' map)"
grep -q 'window=Tower' <<<"$SAID" || fail "no info window: $SAID"
drive 'map window Tower' >/dev/null
shows 'window Tower'
drive 'tap-text Zoom in' >/dev/null
shows 'idle 51.506,-0.075 z13.0'
drive rotate 'wait 1000' >/dev/null
SAID="$(drive map)"
grep -q 'camera=51.50550,-0.07540 zoom=13.00' <<<"$SAID" || fail "the camera is lost by a rotation: $SAID"
stop
echo "OK: markers and buttons by name, the info window, the camera after a rotation"

# A server whose tiles are all one color.
python3 - "$TMP" <<'PY' &
import http.server, struct, sys, zlib
raw = b"".join(b"\0" + b"\xff\x80\x00" * 8 for _ in range(8))
chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 8, 8, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
class Tiles(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.end_headers()
        self.wfile.write(png)
    def log_message(self, *a):
        open(sys.argv[1] + "/asked", "a").write(self.path + "\n")
server = http.server.HTTPServer(("127.0.0.1", 0), Tiles)
open(sys.argv[1] + "/port", "w").write(str(server.server_port))
server.serve_forever()
PY
SERVER=$!
trap 'kill $SERVER 2>/dev/null; stop; rm -rf "$TMP"' EXIT
for _ in $(seq 1 40); do [[ -s "$TMP/port" ]] && break; sleep 0.1; done
start --experimental-gms-maps --jvm "-Dapksim.maps.tiles=http://127.0.0.1:$(cat "$TMP/port")/{z}/{x}/{y}.png" --jvm "-Dapksim.maps.cache=$TMP/tiles" --fresh
shows 'loaded'
drive 'wait 500' "shot $TMP/shot.png" >/dev/null
stop
grep -q '^/12/' "$TMP/asked" || fail "no tile was asked for"
echo "OK: tiles from a server"

"$ROOT/apksim" --instrument "$TEST_APK" --experimental-gms-maps "$APK" >"$TMP/tests" 2>&1 || true
grep -E '^OK \([0-9]+ tests\)' "$TMP/tests" || { sed -n '/^There w/,$p' "$TMP/tests"; fail "the fixture's tests"; }

echo "maps-pilot-check: ALL PASSED"
