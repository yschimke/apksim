#!/usr/bin/env python3
"""What an app plays is heard: AudioTrack, MediaPlayer and SoundPool, as `audiowatch` gives it (docs/internals/media.md).

    scripts/sound-check.py [LAUNCHER]

testapks/sound-fixture plays a steady tone in each way and format, each of its own pitch, so a wrong decoder, rate or
file is a wrong note. The sound comes from the control port, so no sound device is needed, and the Mac stays silent."""
import base64
import pathlib
import re
import socket
import struct
import subprocess
import sys
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
LAUNCHER = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "apksim")
# Beside this script where only the scripts are mounted (ci-smoke.sh), else in the checkout.
APK = next(p for p in (pathlib.Path("sound-fixture.apk"), ROOT / "testapks/sound-fixture/sound-fixture.apk") if p.exists())
failed = 0


def check(what, right, got=""):
    global failed
    failed += not right
    print(("ok   " if right else "FAIL ") + what + (f": {got}" if got else ""), flush=True)


class Device:
    def __init__(self, *args):
        self.process = subprocess.Popen([LAUNCHER, *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        self.log = []
        for line in self.process.stdout:
            self.log.append(line)
            if m := re.search(r"control port (\d+)", line):
                self.port = int(m[1])
                break
        else:
            raise SystemExit("apksim did not start: " + "".join(self.log))
        threading.Thread(target=lambda: self.log.extend(self.process.stdout), daemon=True).start()
        self.lines, self.feed = self.connect(), self.connect()
        check("audiowatch", self("audiowatch", self.feed) == "ok audiowatch")
        self.chunks = []  # (when it plays, track, rate, left channel)
        threading.Thread(target=self.listen, daemon=True).start()
        self.packets = []  # when a line came for a listener that asks for Opus, as a browser's tab does
        opus = self.connect()
        self("audiowatch opus", opus)
        threading.Thread(target=lambda: [self.packets.append(time.time()) for _ in opus], daemon=True).start()

    def connect(self):
        return socket.create_connection(("127.0.0.1", self.port), 240).makefile("rw", encoding="utf-8", newline="\n")

    def __call__(self, command, lines=None):
        lines = lines or self.lines
        lines.write(command + "\n")
        lines.flush()
        return lines.readline().rstrip("\n")

    def listen(self):
        for line in self.feed:
            _, at, track, rate, channels, data = line.split()
            raw = base64.b64decode(data)
            samples = struct.unpack(f"<{len(raw) // 2}h", raw)[:: int(channels)]
            self.chunks.append((int(at) / 1e6, int(track), int(rate), samples))

    def play(self, way):
        """Presses a button and forgets what was heard before."""
        self.chunks.clear()
        self.pressed = time.time()
        answer = self(f"tap-text {way}")
        if not answer.startswith("tapped"):
            check(f"the button {way}", False, answer)

    def heard(self, seconds, since=0.0):
        """(pitch, peak, seconds of sound) of the loud part from [since] to [seconds] after the button."""
        time.sleep(max(0, self.pressed + seconds - time.time()) + 0.1)
        crossings, frames, peak, length = 0, 0, 0, 0.0
        before = {}
        for at, track, rate, samples in list(self.chunks):
            if not self.pressed + since <= at < self.pressed + seconds or max(map(abs, samples)) < 200:
                continue
            last = before.get(track, 0)
            for s in samples:
                crossings += last < 0 <= s
                last = s
            before[track] = last
            length += len(samples) / rate
            peak = max(peak, max(map(abs, samples)))
        return (crossings / length if length else 0), peak, length

    def tone(self, way, pitch, seconds, what=None):
        """Plays a way that sounds for [seconds] at [pitch]."""
        self.play(way)
        hz, peak, length = self.heard(seconds + 1.5)
        good = abs(hz - pitch) < pitch * 0.03 and seconds - 0.25 < length < seconds + 0.15
        check(what or way, good, f"{hz:.0f} Hz for {length:.2f} s, peak {peak} (should be {pitch} Hz for {seconds} s)")

    def quit(self):
        self("quit")
        try:
            self.process.wait(20)
        except subprocess.TimeoutExpired:
            self.process.terminate()


def ways(d):
    d.tone("track", 440, 2, "AudioTrack, one long write")
    late = min((at for at, *_ in d.chunks), default=9e9) - d.pressed
    check("which is heard as it plays, not after", late < 1, f"{late:.2f} s after the button")
    for way, pitch in ("wav", 500), ("mp3", 600), ("ogg", 700), ("opus", 800), ("m4a", 900), ("movie", 1000), ("webm", 1300):
        d.tone(way, pitch, 3, f"MediaPlayer, {way}")
    d.play("loop")
    hz, _, length = d.heard(3, 1)
    check("a loop goes on", abs(hz - 1100) < 40 and length > 1.7, f"{hz:.0f} Hz for {length:.2f} of 2 s")
    d.play("pause")
    check("pause", d.heard(1.2, 0.4)[2] == 0)
    d.play("resume")
    check("start again", d.heard(1.5, 0.5)[2] > 0.8)
    packets = sum(t > d.pressed + 0.5 for t in d.packets)
    check("and by a listener of Opus", packets > 20, f"{packets} packets")
    d.play("stop")
    check("release", d.heard(1.2, 0.4)[2] == 0)
    d.play("quiet")
    _, peak, _ = d.heard(1)
    check("setVolume(0.1)", 1000 < peak < 1500, f"peak {peak}")
    d.play("stop")
    d.play("m4a")
    time.sleep(0.4)
    d.play("seek")
    hz, _, length = d.heard(3)
    check("seekTo(1500) leaves 1.5 s", abs(hz - 900) < 40 and 1.2 < length < 1.9, f"{hz:.0f} Hz for {length:.2f} s")
    d.play("mp3")
    d.heard(1)
    d.play("speed")
    hz, _, length = d.heard(2.5, 0.3)
    check("a speed of 2", abs(hz - 1200) < 60 and length < 1.4, f"{hz:.0f} Hz")
    d.play("early")
    hz, _, _ = d.heard(1, 0.2)
    check("a speed set before prepare", abs(hz - 900) < 40, f"{hz:.0f} Hz")
    d.play("seek-fast")
    hz, _, length = d.heard(2)
    check("a seek at that speed", abs(hz - 900) < 40 and 0.4 < length < 1, f"{hz:.0f} Hz for {length:.2f} s")
    d.play("next")
    first, second = d.heard(0.5)[0], d.heard(3, 1.3)
    check("setNextMediaPlayer", abs(first - 1100) < 60 and abs(second[0] - 600) < 20 and second[1] > 5000, f"{first:.0f} Hz, then {second[0]:.0f} Hz")
    d.heard(4.5)
    d.tone("effect", 1200, 0.8, "SoundPool, Ogg Vorbis")
    d.tone("effect-mp3", 600, 3, "SoundPool, MP3")
    d.tone("fast", 2400, 0.4, "SoundPool at twice the rate")
    d.play("effects-loop")
    hz, _, length = d.heard(3, 1)
    check("a sound that repeats", abs(hz - 1200) < 40 and length > 1.7, f"{hz:.0f} Hz for {length:.2f} of 2 s")
    d.play("effects-pause")
    check("autoPause", d.heard(1.2, 0.4)[2] == 0)
    d.play("effects-resume")
    check("autoResume", d.heard(1.5, 0.5)[2] > 0.8)
    d.play("effects-stop")
    check("stop", d.heard(1.2, 0.4)[2] == 0)


def alone():
    d = Device("--headless", "--control", "auto", "--audio", "mute", "--fresh", str(APK))
    try:
        d("settle")
        ways(d)
    finally:
        d.quit()


def shared():
    """The same feed of a device with several apps, which is every app's (`os --headless`)."""
    d = Device("os", "--headless", "--control", "auto", "--open", str(APK), "--", "--audio", "mute", "--fresh", "--data-slots", "sound")
    try:
        d("settle")
        d.tone("mp3", 600, 3, "MediaPlayer on a device with several apps")
    finally:
        d.quit()


# Side by side: they mostly wait.
def run(part):
    try:
        part()
    except BaseException as e:  # a thread's own would be forgotten
        check(part.__name__, False, repr(e))


threads = [threading.Thread(target=run, args=(t,)) for t in (alone, shared)]
for t in threads:
    t.start()
for t in threads:
    t.join()
print("sound-check:", "ok" if not failed else f"{failed} failed")
sys.exit(1 if failed else 0)
