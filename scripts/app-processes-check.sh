#!/bin/bash
# An app's other processes (docs/internals/app-processes.md, issue 877): the fixture in testapks/process-fixture checks,
# from its default process, what a device guarantees across an app's processes, and logs each. Run here with --processes
# declared and a saved launch option that only the launch itself may take, where all must pass. A permission granted and
# revoked later, changes to the device (theme, locale, network, settings...) and one that --broadcast sends must reach the other process, and no process may be left once the app has quit.
# Usage: app-processes-check.sh [FIXTURE_APK]     (APKSIM=LAUNCHER, a built checkout's by default)
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
LAUNCHER="${APKSIM:-$ROOT/apksim}"
APK="${1:-$ROOT/testapks/process-fixture/process-fixture.apk}"
LOG="$(mktemp)"
CONFIG="$(mktemp -d)"
trap 'kill "$PID" 2>/dev/null; rm -rf "$LOG" "$CONFIG"' EXIT
echo "--fresh" > "$CONFIG/defaults.conf"  # emptied again as another process starts, the data would go under the app
APKSIM_CONFIG_DIR="$CONFIG" APKSIM_LOGCAT=1 "$LAUNCHER" --headless --processes declared --permissions grant --clock 2024-02-03T04:05:06Z --control auto --data-slots processcheck \
  --broadcast "dev.apksim.processes.SHELL;es:text=sent" "$APK" > "$LOG" 2>&1 &
PID=$!
for _ in $(seq 1 720); do
  grep -q "Processes: DONE" "$LOG" && break
  kill -0 "$PID" 2>/dev/null || break
  sleep 0.25
done
grep -oE "Processes: (PASS|FAIL|DONE).*" "$LOG" | sed 's/^Processes: //'
FAILED=0
grep -qE "Processes: DONE ([0-9]+)/\1$" "$LOG" || { FAILED=1; echo "--- log"; tail -40 "$LOG"; }
kill -0 "$PID" 2>/dev/null || { echo "app-processes-check: FAILED, the app has ended"; exit 1; }
PORT="$(sed -nE 's/^\[apksim\] control port ([0-9]+).*/\1/p' "$LOG" | head -1)"
reaches() {  # NAME, COMMAND, what the fixture's line must have, which line (CAMERA in :remote)
  python3 "$HERE/drive.py" "$PORT" "$2" > /dev/null
  for _ in $(seq 1 80); do
    LAST="$(grep "${4:-CAMERA in :remote}" "$LOG" | tail -1)"
    [[ "$LAST" == *"$3"* ]] && break
    sleep 0.25
  done
  if [[ "$LAST" == *"$3"* ]]; then echo "PASS $1 reaches the other process"
  else FAILED=1; echo "FAIL $1: $LAST"; fi
}
reaches "a revoked permission" "permission revoke CAMERA" ":remote false"
reaches "a granted permission" "permission grant CAMERA" ":remote true"
DEVICE="DEVICE in :remote"
reaches "the dark theme" "appearance dark" "remote dark " "$DEVICE"
reaches "the locale" "locale fr-FR" " fr-FR " "$DEVICE"
reaches "the font scale" "fontscale 1.3" " font=1.3 " "$DEVICE"
reaches "onConfigurationChanged (Application, service)" "fontscale 1.2" " told=1.2,1.2 " "$DEVICE"
reaches "a memory warning" "memory low" " trimmed=10 " "$DEVICE"
reaches "the time zone" "timezone Asia/Tokyo" " zone=Asia/Tokyo " "$DEVICE"
reaches "the animation scale" "animscale 0" " anim=0.0 " "$DEVICE"
reaches "the clock" "clock 2031-01-02T03:04:05Z" " year=2031" "$DEVICE"
# At the end of 2032 in Tokyo, where a clock that ran on would be in 2033 by the time the line is looked for.
reaches "a frozen clock" "clock 2032-12-31T14:59:59.990Z frozen" " year=2032" "$DEVICE"
reaches "the battery" "battery 12 unplugged" " battery=12 " "$DEVICE"
reaches "going offline" "network offline" " network=off " "$DEVICE"
reaches "settings put" "tabshell full $(printf 'settings put global process_check 5' | base64)" " setting=5 " "$DEVICE"
python3 "$HERE/drive.py" "$PORT" "debug rtl on" > /dev/null
sleep 1
if grep -q "remote\] .*control .*debug rtl on$" "$LOG"; then echo "PASS right to left reaches the other process"
else FAILED=1; echo "FAIL rtl: $(grep "debug rtl" "$LOG" | tail -3)"; fi
python3 "$HERE/drive.py" "$PORT" "sensor steps 5" "sensor steps +7" "sensor tilt +10 20" \
  "biometrics auto" "biometrics unenroll" "biometrics enroll" > /dev/null
sleep 1
if grep -q "remote\] .*control .*sensor steps 12$" "$LOG"; then echo "PASS a step count that was added to reaches the other process"
else FAILED=1; echo "FAIL steps: $(grep "sensor steps" "$LOG" | tail -3)"; fi
if grep -q "remote\] .*control .*sensor tilt +10 20$" "$LOG"; then echo "PASS a tilt with a sign reaches it as it is"
else FAILED=1; echo "FAIL tilt: $(grep "sensor tilt" "$LOG" | tail -3)"; fi
REMOTE="$(sed -nE 's/^\[apksim\] process [^ ]*:remote started, pid ([0-9]+),.*/\1/p' "$LOG" | tail -1)"
kill -9 "$REMOTE"  # the watcher's binding starts it again
WANT="zone=Asia/Tokyo anim=0.0 setting=5 network=off"
for _ in $(seq 1 240); do
  LAST="$(grep "DEVICE at start" "$LOG" | tail -1)"
  [[ "$LAST" == *"$WANT"* ]] && break
  sleep 0.25
done
if [[ "$LAST" == *"$WANT"* ]]; then echo "PASS a process that starts then has them in Application.onCreate"
else FAILED=1; echo "FAIL a process that starts then has: $LAST"; fi
reaches "the theme, locale and font scale" "ping" "remote dark fr-FR font=1.2 $WANT" "$DEVICE"
reaches "and the battery" "ping" " battery=12 " "$DEVICE"
for _ in $(seq 1 40); do  # the new process is told of them one by one, as this looks
  [ "$(grep -c "remote\] .*control .*biometrics enroll$" "$LOG")" -lt 2 ] || break
  sleep 0.25
done
if [ "$(grep -c "remote\] .*control .*biometrics enroll$" "$LOG")" = 2 ] && [ "$(grep -c "remote\] .*control .*biometrics auto$" "$LOG")" = 1 ]; then
  echo "PASS and not an automatic match that an unenroll ended"
else FAILED=1; echo "FAIL biometrics: $(grep "biometrics" "$LOG" | tail -8)"; fi
reaches "a later change" "network online" " network=on " "$DEVICE"
answers() {  # NAME, COMMAND, what the answer must have
  LAST="$(python3 "$HERE/drive.py" "$PORT" "$2" 2>&1)"
  if [[ "$LAST" == *"$3"* ]]; then echo "PASS $1"; else FAILED=1; echo "FAIL $1: $LAST"; fi
}
answers "the other process's jobs are listed" "jobs" "[:remote] 77: .RemoteJob"
answers "one of its jobs runs when asked" "jobs run 77" "[:remote] ran job 77"
peer() { sed -nE "s/.*Processes: PEER $1 ([A-Za-z0-9+/=]+)$/system broadcast \\1/p" "$LOG" | tail -1; }  # another app's, as `apksim os` hands it over
answers "another app's broadcast to an exported receiver of the other process" "$(peer exported)" "ok 1"
reaches "it" "ping" "remote PeerReceiver exported" "PEER in"
answers "one to the package is not for its receiver that is not exported" "$(peer package)" "ok 0"
answers "nor one without the permission for one that asks for it" "$(peer guarded)" "ok 0"
# The end of airplane mode gives the conditions from before it back, and does nothing where it is not on: a process that
# starts after either must find conditions, not `airplane-off`, which are none.
AIRPLANE_OFF="tabshell full $(printf 'cmd connectivity airplane-mode disable' | base64)"
python3 "$HERE/drive.py" "$PORT" "network 3g" "network offline" "$AIRPLANE_OFF" "$AIRPLANE_OFF" > /dev/null
reaches "the end of airplane mode" "ping" " network=on " "$DEVICE"
STARTS="$(grep -c "DEVICE at start" "$LOG")"
kill -9 "$(sed -nE 's/^\[apksim\] process [^ ]*:remote started, pid ([0-9]+),.*/\1/p' "$LOG" | tail -1)"
for _ in $(seq 1 240); do
  [[ "$(grep -c "DEVICE at start" "$LOG")" -gt "$STARTS" ]] && break
  sleep 0.25
done
LAST="$(grep "DEVICE at start" "$LOG" | tail -1)"
if [[ "$(grep -c "DEVICE at start" "$LOG")" -gt "$STARTS" && "$LAST" == *" network=on "* ]]; then echo "PASS a process starts after airplane mode was turned off"
else FAILED=1; echo "FAIL no process starts after airplane mode was turned off: $LAST"; grep "unknown network profile" "$LOG" | tail -1; fi
if [[ "$(grep -c "remote\] .*control .*network 3g$" "$LOG")" -ge 2 ]]; then echo "PASS the conditions from before airplane mode reach the other process"
else FAILED=1; echo "FAIL conditions after airplane mode: $(grep "remote\] .*control .*network" "$LOG" | tail -5)"; fi
if grep -q "SHELL in dev.apksim.processes:remote sent" "$LOG"; then echo "PASS --broadcast reaches the other process"
else FAILED=1; echo "FAIL --broadcast did not reach the other process"; fi
# An activity that runs in :web, on the app's screen: its picture, and what the user does there.
am() { echo "tabshell full $(printf "am start -n dev.apksim.processes/.$1" | base64 | tr -d '\n')"; }
web() {  # NAME, COMMAND ("" for none), what a line of the fixture's activity must say after it
  local from; from="$(wc -l < "$LOG")"
  [ -z "$2" ] || python3 "$HERE/drive.py" "$PORT" "$2" > /dev/null
  for _ in $(seq 1 240); do
    tail -n "+$((from + 1))" "$LOG" | grep -qF "Processes: WEB $3" && { echo "PASS $1"; return; }
    sleep 0.25
  done
  FAILED=1; echo "FAIL $1:"; tail -n "+$((from + 1))" "$LOG" | grep "Processes: WEB" | tail -5
}
colour() {  # of FILE's pixel at X, Y
  PYTHONPATH="$HERE" python3 -c 'import sys; from png_pixels import read_png; print("%02x%02x%02x" % read_png(sys.argv[1])[2](int(sys.argv[2]), int(sys.argv[3]))[:3])' "$CONFIG/$1.png" "$2" "$3"
}
pixel() {  # NAME, X, Y, the colour there
  local at
  for _ in $(seq 1 40); do
    python3 "$HERE/drive.py" "$PORT" "shot $CONFIG/web.png" > /dev/null
    at="$(colour web "$2" "$3")"
    [[ "$at" == "$4" ]] && { echo "PASS $1"; return; }
    sleep 0.25
  done
  FAILED=1; echo "FAIL $1: $at, not $4"
}
python3 "$HERE/drive.py" "$PORT" "settle" "shot $CONFIG/main.png" > /dev/null
MAIN="$(colour main 20 1700)"
web "an activity of another process starts" "$(am WebActivity)" "WebActivity resumed"
pixel "and is on the screen" 400 900 3366cc
answers "it is the one in front" "stack" "dev.apksim.processes.WebActivity=resumed; dev.apksim.processes.MainActivity=stopped"
web "a tap reaches it" "tap 300 900" "WebActivity touch ACTION_UP 1 at 300,900"
web "two fingers do" "pinch 400 900 100 300" "WebActivity touch ACTION_POINTER_UP(0) 2 at 250,900"
web "the wheel does" "wheel 400 900 2" "WebActivity wheel 2.0"
web "typed text does" "type hé 1" "WebActivity text hé 1"
web "a key does" "key DEL" "WebActivity text hé "
web "Home stops it, and its process is then in the background" "home" "WebActivity is behind, importance 400"
web "and the way back resumes it" "resume" "WebActivity resumed"
web "another theme makes it anew there, with what was typed" "appearance light" "WebActivity text hé "
web "Back ends it" "back" "WebActivity destroyed"
pixel "and the one below is on the screen" 20 1700 "$MAIN"
web "a dialog of another process opens" "$(am WebDialog)" "WebDialog resumed"
pixel "and is on the screen" 411 800 3366cc
DIALOG="$(colour web 20 1700) $(colour web 20 10)"  # there, and behind the status bar
if [[ "$DIALOG" != *000000* && "$DIALOG" != "$MAIN"* ]]; then echo "PASS with the one below, dimmed, around it"
else FAILED=1; echo "FAIL around the dialog: $DIALOG, the one below is $MAIN"; fi
web "Back ends that" "back" "WebDialog destroyed"
python3 "$HERE/drive.py" "$PORT" "$(am WebActivity)" "wait 1500" "$(am WebDialog)" "wait 1500" "home" "wait 1000" "resume" "wait 1500" > /dev/null
web "a dialog over another activity of that process is on top after Home and back" "tap 411 800" "WebDialog touch ACTION_UP 1 at 411,800"
python3 "$HERE/drive.py" "$PORT" "back" "settle" "back" "settle" > /dev/null
FROM="$(wc -l < "$LOG")"
web "one that takes long to pause starts" "$(am "WebActivity --es do slow")" "WebActivity resumed"
web "and one of the default process over it" "$(am AnswerActivity)" "AnswerActivity created"
first() {  # NAME, two lines of the activities: which one came first since FROM
  LAST="$(tail -n "+$((FROM + 1))" "$LOG" | grep -oE "$2|$3" | head -2 | tr '\n' ' ')"
  if [[ "$LAST" == "$2 $3 "* ]]; then echo "PASS $1"; else FAILED=1; echo "FAIL $1: $LAST"; fi
}
first "which is made once the first has paused" "WebActivity paused" "AnswerActivity created"
python3 "$HERE/drive.py" "$PORT" "wait 1500" "back" "settle" > /dev/null
python3 "$HERE/drive.py" "$PORT" "$(am HereDialog)" "wait 500" "$(am "WebActivity --es do slow")" "wait 1500" > /dev/null
FROM="$(wc -l < "$LOG")"
web "the one below resumes when it ends" "back" "HereDialog resumed"
first "once it has paused" "WebActivity paused" "HereDialog resumed"
python3 "$HERE/drive.py" "$PORT" "back" "wait 500" "$(am WebActivity)" "wait 1500" > /dev/null
web "a dialog of the default process takes the focus from it" "$(am HereDialog)" "WebActivity focus false"
web "and gives it back" "back" "WebActivity focus true"
python3 "$HERE/drive.py" "$PORT" "$(am "AnswerActivity --es stay 1")" "wait 1000" > /dev/null
web "one over the default process's puts that in the background" "$(am WebActivity)" "AnswerActivity is behind, importance 400"
python3 "$HERE/drive.py" "$PORT" "back" "settle" > /dev/null
web "a process whose activity in front has finished is in the background" "$(am "WebActivity --es do finish")" "WebActivity is gone, importance 400"
python3 "$HERE/drive.py" "$PORT" "back" "settle" "back" "settle" "$(am "WebActivity --es do slow")" "wait 1500" > /dev/null
FROM="$(wc -l < "$LOG")"
python3 "$HERE/drive.py" "$PORT" "home" "resume" "$(am HereDialog)" "wait 1500" > /dev/null
LAST="$(tail -n "+$((FROM + 1))" "$LOG" | grep -oE "WebActivity (paused|resumed)|HereDialog resumed" | tr '\n' ' ')"
if [[ "$LAST" == "WebActivity paused WebActivity resumed WebActivity paused HereDialog resumed "* ]]; then echo "PASS a start waits for the last pause, not for the stop before it"
else FAILED=1; echo "FAIL the pause after a slow stop: $LAST"; fi
web "touches go through a window that takes none" "$(am "WebDialog --es do through")" "WebDialog resumed"
web "to the default process's below" "tap 411 800" "HereDialog touch ACTION_UP"
web "and the wheel does" "wheel 411 800 2" "HereDialog wheel 2.0"
python3 "$HERE/drive.py" "$PORT" "type solid" "settle" > /dev/null
web "until it takes them" "tap 411 800" "WebDialog touch ACTION_UP 1 at 411,800"
python3 "$HERE/drive.py" "$PORT" "type beside" "settle" > /dev/null
web "one that is not touch modal leaves those beside it" "tap 100 200" "HereDialog touch ACTION_UP"
web "and has its own" "tap 411 800" "WebDialog touch ACTION_UP 1 at 411,800"
python3 "$HERE/drive.py" "$PORT" "back" "settle" "back" "settle" "back" "settle" "$(am WebDialog)" "wait 1000" "type hidden" > /dev/null
pixel "a window that hides itself leaves the one below" 20 1700 "$MAIN"
python3 "$HERE/drive.py" "$PORT" "back" "settle" "$(am HereDialog)" "wait 500" > /dev/null
FROM="$(wc -l < "$LOG")"
web "a redirect of another process leads back to the one below" "$(am "WebActivity --es do redirect")" "HereDialog resumed"
first "which hears of it before it resumes" "HereDialog new intent" "HereDialog resumed"
python3 "$HERE/drive.py" "$PORT" "back" "settle" > /dev/null

# The commands that read the screen: the process that has it answers.
python3 "$HERE/drive.py" "$PORT" "$(am WebActivity)" > /dev/null
answers "settle waits for its first picture" "settle" "settled in"
answers "nodes are those of the other process" "nodes" 'clickable text="More" role="Button"'
answers "ui find looks there" "ui find text=More" '"count":1'
answers "ui tree is its" "ui tree" '"activity":"dev.apksim.processes.WebActivity"'
answers "viewtree writes its views" "viewtree $CONFIG/views" "ok, "
if grep -q "Button" "$CONFIG/views"; then echo "PASS where it was asked to"; else FAILED=1; echo "FAIL no buttons in viewtree's file"; fi
answers "uiautomator dumps it" "tabshell full $(printf 'uiautomator dump /sdcard/web.xml' | base64)" "ok 0"
answers "tap-text taps there" "tap-text More" "tapped "
answers "settle waits for what comes of it" "settle" "settled in"
answers "which is there then" "nodes" 'text="More of '
answers "tap-text says what is not there" "tap-text Nowhere" "not found: Nowhere"
REV="$(python3 "$HERE/drive.py" "$PORT" "ui rev" | grep -oE '"rev":[0-9]+' | cut -d: -f2)"
if [ "${#REV}" -gt 9 ]; then echo "PASS its ui revisions are far from the default process's"; else FAILED=1; echo "FAIL ui rev: $REV"; fi
answers "it leads to an activity of the default process" "tap-text Elsewhere" "tapped "
answers "wait sees that come" "wait until text=In dev.apksim.processes timeout=8000" "ok "
answers "ui tree is that one's, whole" "ui tree since=$REV" "AnswerActivity"
python3 "$HERE/drive.py" "$PORT" "back" > /dev/null
answers "wait-tree sees the way back" "wait-tree 5000" "WebActivity"
python3 "$HERE/drive.py" "$PORT" "$(am "WebActivity --es do slow")" "settle" "tap 88 1510" > /dev/null
answers "tap-text goes behind a tap that the other process has yet to do" "tap-text Tapped" "tapped "
python3 "$HERE/drive.py" "$PORT" "back" "settle" > /dev/null

# The display.
web "a turn of the display reaches it" "rotate right" "WebActivity is 1782x822 turned 1"
python3 "$HERE/drive.py" "$PORT" "settle" > /dev/null
pixel "and is on the screen" 1700 300 3366cc
web "a turn back does" "rotate left" "WebActivity is 822x1782 turned 0"
web "another size does" "size 500x700" "WebActivity is 1000x1400 turned 0"
web "a folding device does" "device pixel-10-pro-fold" "WebActivity is 2076x2152 turned 0"
web "and its cover display" "fold closed" "WebActivity is 1079x2364 turned 0"
web "one that ends its process starts" "$(am "WebActivity --es do kill")" "WebActivity created in"
for _ in $(seq 1 80); do  # both of its activities go; one that is in front would be brought there, not started
  python3 "$HERE/drive.py" "$PORT" "activity" | grep -q MainActivity && break
  sleep 0.25
done
web "a process that starts then has that display" "$(am WebActivity)" "WebActivity is 1079x2364 turned 0"
web "the phone again" "device phone" "WebActivity is 822x1782 turned 0"

# The system bars, and a permission.
bars() { python3 "$HERE/drive.py" "$PORT" "$1" "settle" > /dev/null; answers "$2" "sysbars" "$3"; }
bars "tap-text Bars" "the bar it hides goes, and the icons are as dark as it asks" "nav=0 darkStatus=1"
bars "swipe 400 1770 400 1500 300" "a swipe brings it back" "nav=48 darkStatus=1"
bars "tap-text Bars" "and it can hide it again" "nav=0 darkStatus=1"
bars "back" "the icons are then as the one below has them" "darkStatus=0"
python3 "$HERE/drive.py" "$PORT" "$(am WebActivity)" "settle" "permission revoke CAMERA" "tap 88 1510" "wait until text=More absent timeout=8000" > /dev/null
answers "wait goes to it behind a tap" "nodes" 'text="More of '
WAITED="$(date +%s%N)"
python3 "$HERE/drive.py" "$PORT" "swipe 400 900 400 700 5000" > /dev/null &
SWIPE=$!
sleep 0.5
answers "but not for longer than it may" "wait until text=Nowhere timeout=1000" "timed out after 1"
WAITED=$((($(date +%s%N) - WAITED) / 1000000))
if [ "$WAITED" -lt 4000 ]; then echo "PASS while a long swipe goes on"; else FAILED=1; echo "FAIL it took $WAITED ms"; fi
wait "$SWIPE"
python3 "$HERE/drive.py" "$PORT" "settle" > /dev/null
web "a permission it asks for is answered" "tap-text Camera" "WebActivity asked 7 android.permission.CAMERA 0 0"
answers "and is the app's" "permission status" "CAMERA"
OTHERS="$(sed -nE 's/^\[apksim\] process .* started, pid ([0-9]+),.*/\1/p' "$LOG")"
kill "$PID" 2>/dev/null
wait "$PID" 2>/dev/null
for _ in $(seq 1 40); do
  LEFT=""
  for P in $OTHERS; do kill -0 "$P" 2>/dev/null && LEFT="$LEFT $P"; done
  [[ -z "$LEFT" ]] && break
  sleep 0.25
done
if [[ -n "$LEFT" ]]; then FAILED=1; echo "FAIL processes left after the app ended:$LEFT"; else echo "PASS no process is left after the app ended"; fi
# An app that starts with an activity of another process: its first frame has that one's picture, and the same start again finds it.
APKSIM_CONFIG_DIR="$CONFIG" APKSIM_LOGCAT=1 "$LAUNCHER" --headless --processes declared --control auto --data-slots processcheck \
  --activity dev.apksim.processes.WebActivity --shot "$CONFIG/first.png" "$APK" > "$LOG" 2>&1 &
PID=$!
for _ in $(seq 1 240); do [ -s "$CONFIG/first.png" ] && break; sleep 0.25; done
sleep 2  # it is in front by now, also where the picture was taken too early
PORT="$(sed -nE 's/^\[apksim\] control port ([0-9]+).*/\1/p' "$LOG" | head -1)"
FIRST="$(colour first 400 900)"
if [[ "$FIRST" == 3366cc ]]; then echo "PASS the first frame of a launch has the picture of another process"
else FAILED=1; echo "FAIL the first frame: $FIRST"; fi
web "text that starts it again is typed" "type again" "WebActivity text again"
python3 "$HERE/drive.py" "$PORT" "wait 1000" > /dev/null
MADE="$(grep -c "WEB WebActivity created" "$LOG")"
if [ "$MADE" = 1 ]; then echo "PASS the same start again finds its task"; else FAILED=1; echo "FAIL $MADE were made"; fi
kill "$PID" 2>/dev/null
wait "$PID" 2>/dev/null
if [[ "$FAILED" == 0 ]]; then echo "app-processes-check: ALL PASSED"; else echo "app-processes-check: FAILED"; exit 1; fi
