#!/usr/bin/env python3
"""`data save` and `--data-from` (SavedData.java) on the test app: scripts/saved-data-check.py [APK]

An app is given preferences, a row in a database it has open, a file on /sdcard, a Settings value and a permission, and saved.
Another launch starts from that, one that is stopped or restarts itself goes on with its own changes, and what may not be saved or used is refused."""
import base64
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
APK = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk")
CAMERA = "android.permission.CAMERA"
failed = 0


def check(what, right, got=""):
    global failed
    failed += not right
    print(("ok   " if right else "FAIL ") + what + ("" if right else f": {got}"), flush=True)


class App:
    def __init__(self, tmp, name, *options, env=None):
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            self.port = s.getsockname()[1]
        self.log = tmp / f"{name}.log"
        self.process = subprocess.Popen([str(ROOT / "apksim"), "--headless", "--control", str(self.port), *options, APK], env=env,
                                        stdout=open(self.log, "w"), stderr=subprocess.STDOUT)
        self.connect()

    def connect(self):
        for _ in range(300):
            try:
                control = socket.create_connection(("127.0.0.1", self.port), 1)
                break
            except OSError:
                if self.process.poll() is not None:
                    raise AssertionError(f"the launch ended: {self.log.read_text()[-2000:]}")
                time.sleep(0.2)
        control.settimeout(60)
        self.lines = control.makefile("rw", encoding="utf-8", newline="\n")

    def send(self, command):
        self.lines.write(f"checked {command}\n")
        self.lines.flush()
        how, _, answer = self.lines.readline().rstrip("\n").partition(" ")
        return how == "ok", answer

    def said(self, command):
        right, answer = self.send(command)
        if not right:
            raise AssertionError(f"{command}: {answer}")
        return answer

    def shell(self, command):
        answer = self.said("tabshell full " + base64.b64encode(command.encode()).decode()).split(" ")
        return base64.b64decode(answer[2]).decode() if len(answer) > 2 else ""

    def state(self):
        rows = json.loads(self.said("db androidx.work.workdb SELECT long_value FROM Preference WHERE `key` = 'saved'"))["rows"]
        return {
            "prefs": json.loads(self.said("prefs")).get("mine", {}).get("n", {}).get("value"),
            "db": rows[0][0] if rows else None,
            "sdcard": self.shell("cat /sdcard/Download/note.txt").strip(),
            "setting": self.shell("settings get secure saved_check").strip(),
            "camera": f"{CAMERA}: granted=true" in self.shell("dumpsys package dev.apksim.composeapp"),
        }

    def quit(self):
        self.send("quit")
        self.process.wait(20)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        if self.process.poll() is None:
            self.process.kill()


def main():
    tmp = pathlib.Path(tempfile.mkdtemp(prefix="saved-data-")).resolve()
    saved = tmp / "saved data"
    typed = str(saved).replace(" ", "%20")
    then = {"prefs": 5, "db": 41, "sdcard": "hello", "setting": "yes", "camera": True}
    with App(tmp, "first", "--fresh", "--data-slots", "savea", "--sdcard-file", "Download/note.txt=text:hello") as app:
        app.said("prefs set mine n int 5")
        app.said("db androidx.work.workdb write INSERT INTO Preference (`key`, long_value) VALUES ('saved', 41)")
        app.shell("settings put secure saved_check yes")
        app.shell(f"pm grant dev.apksim.composeapp {CAMERA}")
        check("before", app.state() == then, app.state())
        about = json.loads(app.said(f"data save {typed}"))
        check("data save: what it says", about["package"] == "dev.apksim.composeapp" and about["path"] == str(saved) and about["files"] > 3
              and about["permissions"] == [CAMERA] and "notes" not in about, about)
        check("data save: no lock or index of the live database in it", not (saved / "data/.lock").exists() and not list(saved.rglob("*-shm")))
        check("data save: its owner's alone", saved.stat().st_mode & 0o777 == 0o700, oct(saved.stat().st_mode))
        for command, why in ((f"data save {typed}", "exists"), (f"data save {tmp} replace", "is not saved data"), ("data", "usage"),
                             (f"data save {typed} over", "usage")):
            right, answer = app.send(command)
            check(f"refused: {command.split()[-1]}", not right and why in answer, answer)
        slot = re.search(r"data=(\S+)", app.said("stats"))[1]
        right, answer = app.send(f"data save {slot}/copy")
        check("refused: into the app's own data", not right and "own data" in answer, answer)
        app.said("prefs set mine n int 6")
        app.said(f"data save {typed} replace")
        check("data save replace", '"6"' in (saved / "data/shared_prefs/mine.xml").read_text())
        app.said("prefs set mine n int 5")
        app.said(f"data save {typed} replace")
        check("nothing is left beside it", sorted(p.name for p in tmp.iterdir()) == ["first.log", "saved data"], list(tmp.iterdir()))
        app.quit()
    # In a slot with other data, which goes.
    with App(tmp, "other", "--fresh", "--data-slots", "saveb") as app:
        app.said("prefs set other n int 1")
        app.quit()
    with App(tmp, "second", "--data-from", str(saved), "--data-slots", "saveb") as app:
        check("--data-from: all of it is there", app.state() == then, app.state())
        check("--data-from: and nothing of what the slot had", "other" not in json.loads(app.said("prefs")))
        app.said("prefs set mine n int 7")
        # An app that is stopped and started again goes on with what it wrote.
        app.shell("am force-stop dev.apksim.composeapp")
        time.sleep(3)
        app.connect()
        check("a stopped app keeps its changes", app.state() == then | {"prefs": 7}, app.state())
        app.said("open apksim://exit?kind=restart")
        time.sleep(3)
        app.connect()
        check("and so does one that restarts itself", app.state() == then | {"prefs": 7} and " restart: " in app.log.read_text(), app.state())
        app.quit()
    # A `cp` that fails, as when a file goes while it walks the folder.
    tools = tmp / "tools"
    tools.mkdir()
    (tools / "cp").write_text(f'#!/bin/sh\n[ "$1" = -pR ] && exit 1\nexec {shutil.which("cp")} "$@"\n')
    (tools / "cp").chmod(0o755)
    with App(tmp, "third", "--data-slots", "saveb", env=os.environ | {"PATH": f"{tools}:{os.environ['PATH']}"}) as app:
        if sys.platform != "darwin":  # where the folder is cloned, with no cp
            right, answer = app.send(f"data save {typed} replace")
            check("a copy without the open databases is not saved", not right and "not saved" in answer, answer)
        check("without the option, the slot is as it was left", app.state() | {"camera": False} == then | {"prefs": 7, "camera": False}, app.state())
        app.quit()
    check("the saved data is unchanged", '"5"' in (saved / "data/shared_prefs/mine.xml").read_text())

    def refused(what, why, *options):
        r = subprocess.run([str(ROOT / "apksim"), "--headless", "--data-slots", "saveb", *options, APK], capture_output=True, text=True, timeout=60)
        check(what, r.returncode != 0 and why in r.stdout + r.stderr, (r.returncode, (r.stdout + r.stderr)[-600:]))

    refused("refused: a test run", "not --instrument", "--data-from", str(saved), "--instrument", APK)
    inside = pathlib.Path(slot).with_name("saveb-0.device") / "sdcard" / "copy"
    shutil.copytree(saved, inside)
    refused("refused: in the slot that would be emptied", "would empty", "--data-from", str(inside))
    check("and it is still there", (inside / "apksim-data.json").exists())
    refused("refused: a folder that is none", "not a folder that", "--data-from", str(tmp))
    about = json.loads((saved / "apksim-data.json").read_text())
    (saved / "apksim-data.json").write_text(json.dumps(about | {"package": "com.example.other"}))
    refused("refused: another app's", "is the data of com.example.other", "--data-from", str(saved))
    print("saved-data-check:", "ok" if not failed else f"{failed} failed (logs: {tmp})")
    return failed != 0


if __name__ == "__main__":
    sys.exit(main())
