#!/usr/bin/env python3
"""The debug tools an app needs nothing for: `strictmode` (StrictModeWatch.java), `leaks` (Leaks.java), `ui theme`
(InspectTheme.java), `reads` (PersonalReads.java) and `persona` (Persona.java), on the test app and its
apksim://debugtools screen: scripts/debug-tools-check.py [APK]

A violation from before Application.onCreate and one of each kind the screen makes, none of apksim's own; a leaked
activity and one that is not, closed and rotated, and the heap dump that has it; the theme's roles and fonts; what the
screen reads of a persona, with and without the permissions, and once there is none."""
import json
import os
import pathlib
import socket
import subprocess
import sys
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
APK = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk")
SCREEN = "dev.apksim.composeapp.DebugToolsActivity"
failed = 0


def check(what, right, got=""):
    global failed
    failed += not right
    print(("ok   " if right else "FAIL ") + what + ("" if right else f": {str(got)[:1500]}"), flush=True)


PERSONA = {
    "name": "Ada Example", "account": "ada@example.com", "phone": "+15550100", "imei": "490154203237518", "androidId": "c4a9f0e1b2d37a8e",
    "clipboard": "copied", "contacts": [{"name": "Zoe Last", "phone": "+1 555-0104"},
                                         {"name": "bob first", "phone": "+1 (555) 0102", "email": "bob@example.com"}]}


def main():
    folder = pathlib.Path(tempfile.mkdtemp(prefix="debug-tools-"))
    log, dump, persona = folder / "log", folder / "heap.hprof", folder / "a persona.json"
    persona.write_text(json.dumps(PERSONA))
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    app = subprocess.Popen([str(ROOT / "apksim"), "--headless", "--fresh", "--data-slots", "debugtools", "--strict-mode",
                            "--reads", "--persona", str(persona),
                            "--control", str(port), APK], stdout=open(log, "w"), stderr=subprocess.STDOUT)
    try:
        for _ in range(300):
            try:
                control = socket.create_connection(("127.0.0.1", port), 1)
                break
            except OSError:
                if app.poll() is not None:
                    raise AssertionError(f"the launch ended: {log.read_text()[-2000:]}")
                time.sleep(0.2)
        control.settimeout(60)
        lines = control.makefile("rw", encoding="utf-8", newline="\n")

        def send(command):
            lines.write(f"checked {command}\n")
            lines.flush()
            how, _, answer = lines.readline().rstrip("\n").partition(" ")
            return how == "ok", answer

        def said(command):
            right, answer = send(command)
            return json.loads(answer) if right else answer

        def show(link):
            send(f"open apksim://debugtools?{link}")
            send("settle")

        send("settle")
        first = said("strictmode")
        stacks = [" ".join(v["stack"]) for v in first["violations"]]
        check("strictmode: on from launch", first["on"], first)
        check("strictmode: what Application.onCreate reads", any("composeapp.ComposeApp.onCreate" in s for s in stacks), stacks)
        check("strictmode: the app's place in each stack, and nothing of what runs it",
              stacks and all("dev.apksim.composeapp." in s and "org.robolectric." not in s for s in stacks), stacks)
        opened = [v for v in first["violations"] if v["type"] == "DiskReadViolation" and "Db.all" in " ".join(v["stack"])]
        check("strictmode: one entry a place, with its count", len(opened) == 1 and opened[0]["count"] > 1, opened)
        check("strictmode clear", said("strictmode clear")["total"] == 0)
        show("strict=slow")
        got = [v for v in said("strictmode")["violations"] if v["type"] == "CustomViolation"]
        check("strictmode: a slow call the app names", len(got) == 1 and got[0]["count"] == 3 and got[0]["message"] == "a slow call of the app"
              and got[0]["stack"][0].startswith(SCREEN + ".slow"), got)
        send("back")
        show("strict=context")
        got = [v for v in said("strictmode")["violations"] if v["type"] == "IncorrectContextUseViolation"]
        check("strictmode: the wrong context, below a shadow", len(got) == 1 and SCREEN in " ".join(got[0]["stack"]), got)
        send("back")
        said("strictmode clear")
        show("strict=unclosed")
        send("back")
        send("settle")
        said("leaks")  # collects garbage while a closed screen is watched
        for _ in range(20):
            got = [v for v in said("strictmode")["violations"] if v["type"] == "LeakedClosableViolation"]
            if len(got) >= 2:
                break
            show("strict=")  # something to collect again
            send("back")
            said("leaks")
            time.sleep(0.2)
        check("strictmode: what was never closed, by where it was opened", any("ParcelFileDescriptor" in " ".join(v["stack"]) for v in got)
              and any("rawQuery" in " ".join(v["stack"]) or "Cursor" in " ".join(v["stack"]) for v in got) and all(SCREEN + ".unclosed" in " ".join(v["stack"]) for v in got), got)
        show("strict=own")
        check("strictmode: says that the app set its own policies", said("strictmode").get("replaced") == ["thread", "vm"])
        check("strictmode on: takes over again", "replaced" not in said("strictmode on"))
        send("back")
        show("strict=own")
        said("strictmode off")
        send("back")
        said("strictmode clear")
        show("strict=slow")
        check("strictmode off", said("strictmode") == {"on": False, "total": 0, "violations": []}, said("strictmode"))
        send("back")
        said("strictmode on")
        show("strict=slow")
        check("strictmode on, in a running app", any(v["type"] == "CustomViolation" for v in said("strictmode")["violations"]))

        # Rotated, so made again, then closed: two activities that nothing holds.
        send("rotate left")
        send("back")
        send("settle")
        got = said("leaks")
        check("leaks: a closed screen and a rotated one are let go", got == {"retained": [], "pending": 0}, got)
        got = said(f"leaks dump {dump}")
        check("leaks dump: nothing to look for, no file", got == {"retained": 0} and not dump.exists(), got)
        show("leak=1")
        send("rotate right")
        send("back")
        send("settle")
        got = said("leaks")
        check("leaks: held, and not yet late", got == {"retained": [], "pending": 2}, got)
        got = said(f"leaks dump {dump}")
        head = dump.read_bytes()[:12] if dump.exists() else b""
        check("leaks dump: waits for both, then writes", got.get("retained") == 2 and got.get("bytes", 0) == dump.stat().st_size and head == b"JAVA PROFILE", got)
        check("leaks dump: the class an analyzer looks for", got["watchClass"].encode().replace(b".", b"/") in dump.read_bytes(), got)
        got = said("leaks")["retained"]
        check("leaks: retained, by class", [r["className"] for r in got] == [SCREEN] * 2 and all(r["ageMs"] >= 5000 for r in got), got)
        for command, why in ((f"leaks dump {dump}", "is there already"), (f"leaks dump {folder}/heap.bin", ".hprof"), ("leaks dump", "usage"),
                             ("leaks what", "usage"), ("strictmode what", "usage")):
            right, answer = send(command)
            check(f"refused: {command.replace(str(folder), 'DIR')}", not right and why in answer, answer)
        check("leaks dump replace", said(f"leaks dump {dump} replace")["retained"] == 2)
        check("leaks clear retained", said("leaks clear retained") == {"retained": [], "pending": 0})

        got = said("ui theme")
        theme = got["themes"][0]
        tokens = theme["resolvedTokens"]
        check("ui theme: Material 3's roles", theme["system"] == "material3" and tokens["colorScheme"]["primary"].startswith("#FF")
              and tokens["typography"]["bodyLarge"]["fontSizeUnit"] == "Sp" and "medium" in tokens["shapes"], theme)
        fonts = got["fonts"]["fonts"]
        check("ui theme: the fonts in use", any("Home" in f["samples"] for f in fonts) and all(f["uses"] > 0 for f in fonts), fonts)

        def personal():
            """What the screen reads, by name, as it shows it."""
            show("personal=1")
            shown = next(line for line in send("nodes")[1].split(" ; ") if 'text="id=' in line).split('text="')[1].split('" role=')[0]
            send("back")
            return dict(line.split("=", 1) for line in shown.replace("\\n", "\n").split("\n"))

        check("persona: as the file has it", said("persona") == PERSONA, said("persona"))
        got = said("reads")
        check("reads: on from launch, Application.onCreate included", got["on"] and any(
            r["detail"] == "android_id" and "composeapp.ComposeApp.onCreate" in " ".join(r["stack"]) for r in got["reads"]), got)
        said("reads clear")
        got = personal()
        check("persona: what needs no permission", (got["id"], got["accounts"], got["clip"]) == (PERSONA["androidId"], PERSONA["account"], "copied"), got)
        check("persona: the rest is guarded", all(got[k] == "SecurityException" for k in ("phone", "contacts", "phones", "filter", "caller", "me")), got)
        for permission in ("READ_CONTACTS", "READ_PHONE_NUMBERS"):
            send(f"permission grant android.permission.{permission}")
        got = personal()
        check("persona: number and contacts, in the app's order", (got["phone"], got["contacts"]) == ("+15550100", "bob first:1,Zoe Last:1"), got)
        check("persona: a selection, a filter and a missing column, a caller, the profile",
              (got["phones"], got["filter"], got["caller"], got["me"]) == ("Zoe Last:+1 555-0104", "bob@example.com:-", "bob first:2", "Ada Example"), got)
        reads = said("reads")["reads"]
        got = {(r["api"], r["data"], r["count"]) for r in reads}
        check("reads: each place once, with its count", {("TelephonyManager.getLine1Number", "phone number", 2), ("AccountManager.getAccounts", "accounts", 2),
              ("ClipboardManager.getPrimaryClip", "clipboard", 2), ("ContentResolver.query", "contacts", 2),
              ("ApplicationPackageManager.getInstalledPackages", "installed apps", 2), ("LocationManager.getLastKnownLocation", "location", 2)} <= got, got)
        check("reads: where in the app", all(any(SCREEN in s for s in r["stack"]) for r in reads if r["data"] != "device id"), reads)
        check("reads: no name or number that was asked for", "bob" not in json.dumps(reads) and "5550102" not in json.dumps(reads), reads)
        check("reads off", said("reads off")["on"] is False and not said("reads clear")["reads"] and personal() and not said("reads")["reads"])
        said("reads on")
        personal()
        check("reads on, in a running app", ("ContentResolver.query", "contacts") in {(r["api"], r["data"]) for r in said("reads")["reads"]})
        for command, why in (("reads what", "usage"), ("persona load", "usage"), (f"persona load {folder}/none.json", "cannot read")):
            right, answer = send(command)
            check(f"refused: {command.replace(str(folder), 'DIR')}", not right and why in answer, answer)
        check("persona clear", said("persona clear") == {})
        got = personal()
        check("persona clear: the device is nobody's again", got["id"] != PERSONA["androidId"] and len(got["id"]) == 16
              and (got["accounts"], got["phone"], got["clip"], got["contacts"]) == ("", "null", "null", "null"), got)
        check("persona load", said(f"persona load {persona}") == PERSONA and personal()["id"] == PERSONA["androidId"])
        send("quit")
        app.wait(20)
        kept = [f.read_text() for f in (pathlib.Path(os.environ.get("APKSIM_HOME") or ROOT / "work") / "cache/data/dev.apksim.composeapp").glob("debugtools-0*/settings.properties")]
        check("persona: the data slot keeps the install's own android_id", len(kept) == 1 and f"secure/android_id={got['id']}" in kept[0], kept)
    finally:
        if app.poll() is None:
            app.kill()
    print(f"debug-tools-check: {failed} failed" if failed else "debug-tools-check: ok")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
