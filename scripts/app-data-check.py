#!/usr/bin/env python3
"""`db`, `prefs` and `datastore` (AppData.java) on the test app, with data written before it starts:
scripts/app-data-check.py [APK]

A database file nobody has open, and one that is no database: listed, read, refused without `write`, changed. Preferences:
read, set by type, removed and cleared, in the file too. A Preferences DataStore with each type. What the log shows of it."""
import base64
import json
import os
import pathlib
import re
import socket
import sqlite3
import struct
import subprocess
import sys
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
APK = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk")
failed = 0


def check(what, right, got=""):
    global failed
    failed += not right
    print(("ok   " if right else "FAIL ") + what + ("" if right else f": {got}"), flush=True)


def field(number, wire, body):
    return bytes([number << 3 | wire]) + (bytes([len(body)]) + body if wire == 2 else body)


def store(entries):
    return b"".join(field(1, 2, field(1, 2, key.encode()) + field(2, 2, value)) for key, value in entries.items())


def main():
    tmp = pathlib.Path(tempfile.mkdtemp(prefix="app-data-"))
    with sqlite3.connect(tmp / "shop.db") as db:
        db.executescript("""CREATE TABLE item (id INTEGER PRIMARY KEY, name TEXT NOT NULL DEFAULT 'x', price REAL, pic BLOB);
            INSERT INTO item VALUES (1, 'tea  pot', 2.5, X'0001'), (2, 'cup', NULL, NULL); CREATE VIEW cheap AS SELECT * FROM item WHERE price < 3;
            PRAGMA user_version = 7;""")
    db.close()
    seeds = {
        "databases/shop.db": (tmp / "shop.db").read_bytes(),
        "databases/broken.db": b"this is no database at all" * 8,
        "shared_prefs/settings.xml": b"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><boolean name=\"dark\" value=\"true\" /><int name=\"opened\" value=\"3\" /></map>",
        "files/datastore/user.preferences_pb": store({"on": field(1, 0, b"\1"), "f": field(2, 5, struct.pack("<f", 0.1)), "n": field(3, 0, b"\7"),
            "s": field(5, 2, "é".encode()), "set": field(6, 2, field(1, 2, b"b") + field(1, 2, b"a")), "d": field(7, 1, struct.pack("<d", 2.5))}),
        "files/datastore/odd.preferences_pb": b"\x0b\xff\xff",
    }
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    options = [x for path, body in seeds.items() for x in ("--data-file", f"{path}={base64.b64encode(body).decode()}")]
    log = open(tmp / "log", "w+")
    app = subprocess.Popen([str(ROOT / "apksim"), "--headless", "--fresh", "--data-slots", "appdata", "--control", str(port), *options, APK],
                           stdout=log, stderr=subprocess.STDOUT)
    try:
        for _ in range(300):
            try:
                control = socket.create_connection(("127.0.0.1", port), 1)
                break
            except OSError:
                if app.poll() is not None:
                    break
                time.sleep(0.2)
        control.settimeout(30)
        lines = control.makefile("rw", encoding="utf-8", newline="\n")

        def send(command):
            lines.write(f"checked {command}\n")
            lines.flush()
            how, _, answer = lines.readline().rstrip("\n").partition(" ")
            return how == "ok", answer

        def said(command):
            right, answer = send(command)
            if not right:
                raise AssertionError(f"{command}: {answer}")
            return json.loads(answer)

        def refused(command, why):
            right, answer = send(command)
            check(f"refused: {command[:50]}", not right and why in answer, answer)

        said_all = {d["name"]: d for d in said("db")["databases"]}
        shop = said_all.get("shop.db", {})
        check("db: the files, and what the app has open", {n for n in said_all if "/" not in n} == {"shop.db", "broken.db", "trips.db"}
              and any(n.endswith("/androidx.work.workdb") and d["open"] and d.get("room") for n, d in said_all.items()), list(said_all))
        live = said("db androidx.work.workdb PRAGMA journal_mode")
        check("db: an open one, asked by its file's name through the app", live["live"] is True and live["rows"] == [["wal"]], live)
        check("db: version and tables", (shop.get("version"), shop.get("open"), [t["name"] for t in shop.get("tables", [])]) == (7, False, ["cheap", "item"]), shop)
        columns = {c["name"]: c for t in shop["tables"] if t["name"] == "item" for c in t["columns"]}
        check("db: columns", columns["id"].get("primaryKey") == 1 and columns["name"] == {"name": "name", "type": "TEXT", "notNull": True, "default": "'x'"}, columns)
        check("db: one that is none says so", "error" in said_all["broken.db"], said_all["broken.db"])
        rows = said("db shop.db SELECT * FROM item ORDER BY id")
        check("db: rows", rows["columns"] == ["id", "name", "price", "pic"] and rows["rows"] == [[1, "tea  pot", 2.5, {"base64": "AAE="}], [2, "cup", None, None]], rows)
        args = base64.b64encode(json.dumps([1, "cup"]).encode()).decode()
        sql = base64.b64encode(b"SELECT id,\n 'a  b' FROM item WHERE id > ? AND name = ?").decode()
        check("db: arguments, and SQL whose spaces count", said(f"db databases/shop.db args={args} sql={sql}")["rows"] == [[2, "a  b"]])
        more = said("db shop.db limit=1 SELECT id FROM item")
        check("db: a limit", more["rows"] == [[1]] and more.get("truncated") is True, more)
        for sql in ("UPDATE item SET price = 1", "PRAGMA user_version = 8", "PRAGMA user_version(8)", "PRAGMA wal_checkpoint", "WITH x AS (SELECT 1) DELETE FROM item", "WITH x AS (SELECT '--') DELETE FROM item",
                    "EXPLAIN PRAGMA query_only=1", "/* SELECT */ DROP TABLE item", "SELECT 1; DROP TABLE item"):
            right, answer = send(f"db shop.db {sql}")
            check(f"refused, or only its first part run: {sql}", not right or "DROP" in sql and "rows" in answer, answer)
        check("db: nothing changed by those", said("db shop.db SELECT count(*), sum(price) FROM item")["rows"] == [[2, 2.5]] and said("db shop.db PRAGMA user_version")["rows"] == [[7]])
        done = said("db shop.db write INSERT INTO item (name) VALUES ('new')")
        check("db: an insert", (done["changes"], done["lastInsertRowId"]) == (1, 3), done)
        check("db: an update", said("db shop.db write UPDATE item SET price = 9 WHERE id > 1")["changes"] == 2)
        said("db shop.db write CREATE INDEX by_name ON item (name)")
        refused("db none.db SELECT 1", "there are")
        refused("db shop.db SELECT nothing FROM item", "while compiling")
        refused("db shop.db write", "usage")
        live = "androidx.work.workdb"
        refused(f"db {live} write BEGIN", "transaction of its own")
        refused(f"db {live} write ;BEGIN", "transaction of its own")
        check("db: an open one, changed through the app", said(f"db {live} write UPDATE Preference SET long_value = 1 WHERE 0")["changes"] == 0)
        data = pathlib.Path(re.search(r"data=(\S+)", send("stats")[1])[1])
        said("db shop.db write PRAGMA journal_mode = WAL")
        said("db shop.db write UPDATE item SET price = 3 WHERE id = 3")
        check("db: a file in WAL mode stays in it", (data / "databases/shop.db").read_bytes()[18] == 2)
        (data / "databases/shop.db-wal").touch()
        refused("db shop.db write DELETE FROM item", "SQLite of its own")
        (data / "databases/shop.db-wal").unlink()

        check("prefs: all", said("prefs").get("settings") == {"dark": {"type": "boolean", "value": True}, "opened": {"type": "int", "value": 3}}, said("prefs"))
        for command in ("set settings a%20key string two%20words 100%", "set settings l long 9007199254740993", "set settings f float 0.1",
                        'set settings tags set ["b","a"]', "remove settings dark", "set fresh new boolean true"):
            right, answer = send("prefs " + command)
            check(f"prefs {command}", right, answer)
        got = said("prefs get settings")
        check("prefs: as set", {k: v["value"] for k, v in got.items()} == {"opened": 3, "a key": "two words 100%", "l": 9007199254740993, "f": 0.1, "tags": ["a", "b"]}, got)
        check("prefs: in the file", "two words 100%" in pathlib.Path(data, "shared_prefs/settings.xml").read_text() and pathlib.Path(data, "shared_prefs/fresh.xml").exists())
        check("prefs: clear", send("prefs clear settings")[0] and said("prefs get settings") == {})
        refused("prefs set settings n int many", "is no int")
        refused("prefs get nothing", "there are")
        refused("prefs set settings n", "usage")
        refused("prefs set a/b k string v", "no /")

        user = said("datastore user")
        check("datastore: each type", {k: (v["type"], v["value"]) for k, v in user.items()} == {"on": ("boolean", True), "f": ("float", 0.1), "n": ("int", 7),
              "s": ("string", "é"), "set": ("set", ["a", "b"]), "d": ("double", 2.5)}, user)
        both = said("datastore")
        check("datastore: one that is none says so, and the other is there", "error" in both.get("odd", {}) and both.get("user") == user, both)
        refused("datastore none", "there are")
        send("quit")
        app.wait(20)
    finally:
        app.kill() if app.poll() is None else None
    log.seek(0)
    text = log.read()
    check("the log has neither a statement nor a value", "two%20words" not in text and "INSERT INTO" not in text and "db shop.db (" in text, [x for x in text.splitlines() if "control" in x][:9])
    print("app-data-check:", "ok" if not failed else f"{failed} failed (log: {tmp}/log)")
    return failed != 0


if __name__ == "__main__":
    sys.exit(main())
