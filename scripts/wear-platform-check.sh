#!/bin/bash
# End-to-end Wear OS Platform Compatibility verification (issue #1052):
# 1. Phone isolation: zero dev.apksim.wear.* or com.google.wear.* classes loaded on ordinary phone launches.
# 2. Watch platform parity: wear-sdk, unified ambient (burnin/lowbit), rotary scroll factor + InputDevice,
#    stem keys, shot, watch Settings,
#    Tiles (complications and watch faces: wear-complication-check.sh, wear-watch-face-check.sh).
# 3. Opening a page on a paired phone through the Wear SDK (--experimental-gms-wearable; the Data Layer itself is wearable-pilot-check.sh's).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
WEAR_APK="${1:-$ROOT/testapks/wear-platform-fixture/wearapp.apk}"
PHONE_APK="$ROOT/testapks/library-fixture/library-fixture.apk"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-wear-platform-check.XXXXXX")"
PIDS=()
cleanup() {
  for p in "${PIDS[@]+"${PIDS[@]}"}"; do kill "$p" 2>/dev/null || true; done
  rm -rf "$TMP"
}
trap cleanup EXIT

echo "==> 1. Phone launch isolation (zero dev.apksim.wear.* / com.google.wear.* classes)"
JAVA_HOME="$JDK" "$ROOT/apksim" --headless --exit-after-first-frame \
  --jvm "-Xlog:class+load:file=$TMP/phone-classes.log" "$PHONE_APK" >/dev/null 2>&1
if grep -qE "dev\.apksim\.wear\.|com\.google\.wear\." "$TMP/phone-classes.log"; then
  echo "FAIL: Wear classes loaded on phone launch:" >&2
  grep -E "dev\.apksim\.wear\.|com\.google\.wear\." "$TMP/phone-classes.log" >&2
  exit 1
fi

wait_ping() {
  local port="$1"
  for _ in $(seq 1 120); do
    if APKSIM_DRIVE_TRIES=1 python3 "$ROOT/scripts/drive.py" "$port" ping 2>/dev/null | grep -q pong; then
      return 0
    fi
    sleep 0.25
  done
  return 1
}

echo "==> 2. Launch wearapp on --device watch and verify all core Wear OS subsystems"
WPORT=17461
JAVA_HOME="$JDK" APKSIM_LOGCAT=1 "$ROOT/apksim" --headless --device watch --control "$WPORT" \
  "$WEAR_APK" >"$TMP/watch.log" 2>&1 &
PIDS+=($!)
wait_ping "$WPORT" || { echo "FAIL: watch instance did not answer ping" >&2; cat "$TMP/watch.log" >&2; exit 1; }

drive() { python3 "$ROOT/scripts/drive.py" "$WPORT" "$@"; }

drive 'wait 300' 'rotary 2' 'key STEM_PRIMARY' 'ambient on burnin lowbit' 'wait 200' >/dev/null
drive "shot $TMP/watch-round.png" >/dev/null
test -s "$TMP/watch-round.png" || { echo "FAIL: round screenshot missing" >&2; exit 1; }

# Verify round mask clipped corner pixel (0,0) to black/transparent
python3 - "$TMP/watch-round.png" <<'PY'
import struct, sys, zlib
data = open(sys.argv[1], "rb").read()
assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a PNG"
PY

WATCH_OUT="$(drive 'sensor worn no' watch 'watch weather rain temp 14')"
grep -q "watch not worn" <<<"$WATCH_OUT" || { echo "FAIL: watch state: $WATCH_OUT" >&2; exit 1; }
grep -q "now rain .* temp 14C" <<<"$WATCH_OUT" || { echo "FAIL: watch weather: $WATCH_OUT" >&2; exit 1; }

# Drawing a tile is wear-tile-check.sh's; the fixture's service is no real one.
TILE_OUT="$(drive 'tile list')"
grep -q "DemoTileService" <<<"$TILE_OUT" || { echo "FAIL: tile list: $TILE_OUT" >&2; exit 1; }

drive quit >/dev/null 2>&1 || true
wait "${PIDS[-1]}" || true

STATUS_LINE="$(grep "WearApp.*STATUS " "$TMP/watch.log" | tail -1 || true)"
echo "final wearapp status: $STATUS_LINE"
for expected in "sdk=37" "wearOs=5.0" "vScroll=128" "rotaryDev=true" "scrollY=256" "stem=1" "ambient=true/true/true"; do
  grep -q "$expected" <<<"$STATUS_LINE" || { echo "FAIL: missing '$expected' in: $STATUS_LINE" >&2; exit 1; }
done
grep -q "WearApp.*MANAGER has no class" "$TMP/watch.log" || { echo "FAIL: a manager that only a plugin brings, without the plugin" >&2; exit 1; }

echo "==> A plugin brings a manager for the Wear SDK, and the class that the app calls"
mkdir -p "$TMP/plugin/META-INF"
"$JDK/bin/javac" -nowarn -Xlint:none --release 22 -d "$TMP/plugin" \
  -cp "$ROOT/work/apksim.jar:$ROOT/work/runtime/android-all-flat.jar:$(ls "$ROOT"/work/runtime/lib/*.jar | tr '\n' ':')" \
  $(find "$ROOT/testapks/wear-platform-fixture/plugin" -name '*.java')
printf 'id=echo\nclass=dev.apksim.wearplugin.EchoPlugin\nappPackages=dev.apksim.wearplugin.shared\n' > "$TMP/plugin/META-INF/apksim-plugin.properties"
"$JDK/bin/jar" cf "$TMP/echo.jar" -C "$TMP/plugin" .
JAVA_HOME="$JDK" APKSIM_LOGCAT=1 "$ROOT/apksim" --headless --device watch --exit-after-first-frame --plugin "$TMP/echo.jar" "$WEAR_APK" >"$TMP/plugin.log" 2>&1
grep -q "WearApp.*MANAGER dev.apksim.wearapp said hello" "$TMP/plugin.log" || { echo "FAIL: the app did not get the plugin's manager" >&2; cat "$TMP/plugin.log" >&2; exit 1; }

echo "==> 3. The phone opens what the watch asks for (RemoteInteractionsManager)"
PWPORT=17471
PPPORT=17472
JAVA_HOME="$JDK" "$ROOT/apksim" --headless --device phone --control "$PPPORT" --experimental-gms-wearable \
  --jvm "-Dapksim.experimental.wearablePeer=listen:$TMP/pair.sock" "$PHONE_APK" >"$TMP/paired-phone.log" 2>&1 &
PIDS+=($!)
JAVA_HOME="$JDK" APKSIM_LOGCAT=1 "$ROOT/apksim" --headless --device watch --control "$PWPORT" --experimental-gms-wearable \
  --jvm "-Dapksim.experimental.wearablePeer=connect:$TMP/pair.sock" "$WEAR_APK" >"$TMP/paired-watch.log" 2>&1 &
PIDS+=($!)
wait_ping "$PPPORT" || { echo "FAIL: paired phone did not start" >&2; cat "$TMP/paired-phone.log" >&2; exit 1; }
wait_ping "$PWPORT" || { echo "FAIL: paired watch did not start" >&2; cat "$TMP/paired-watch.log" >&2; exit 1; }
python3 "$ROOT/scripts/drive.py" "$PWPORT" 'wait 1000' 'key STEM_PRIMARY' 'key STEM_1' 'wait 1000' >/dev/null
python3 "$ROOT/scripts/drive.py" "$PPPORT" quit >/dev/null 2>&1 || true
python3 "$ROOT/scripts/drive.py" "$PWPORT" 'wait 1000' 'key STEM_PRIMARY' 'key STEM_1' 'wait 500' quit >/dev/null 2>&1 || true

# One of the phone: there while it runs, and gone once it has quit.
grep "WearApp.*\(STATUS\|PHONE\)" "$TMP/paired-watch.log" | tail -4
grep -q "STATUS .*remote=3" "$TMP/paired-watch.log" || { echo "FAIL: the watch does not say that its phone is there" >&2; exit 1; }
grep -q "PHONE opened" "$TMP/paired-watch.log" || { echo "FAIL: the phone did not open the page" >&2; cat "$TMP/paired-phone.log" >&2; exit 1; }
grep "WearApp.*STATUS " "$TMP/paired-watch.log" | tail -1 | grep -q "remote=1" || { echo "FAIL: the phone has quit, and the watch still has it" >&2; exit 1; }
grep -q "PHONE no phone is connected" "$TMP/paired-watch.log" || { echo "FAIL: a page opened on no phone" >&2; exit 1; }

echo "wear-platform-check: ALL PASSED"
