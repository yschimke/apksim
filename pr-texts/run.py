#!/usr/bin/env python3
"""run.py create | update | show. Opens the five PRs, then fills their numbers into the descriptions."""
import json, os, re, subprocess, sys
os.chdir(os.path.dirname(os.path.abspath(__file__)))
R = "aglose/apksim"
NEW = json.load(open("new.json"))
def gh(*a, **k): return subprocess.run(["gh", *a], check=True, capture_output=True, text=True, **k).stdout.strip()
def find(b):
    ps = json.loads(gh("api", f"repos/{R}/pulls?state=all&head=yschimke:{b}"))
    return ps[0] if ps else None
def put(n, body):
    assert "@wear" not in body and not re.search(r"claude|requested by", body, re.I), n
    gh("api", "-X", "PATCH", f"repos/{R}/pulls/{n}", "--input", "-", input=json.dumps({"body": body}))
    got = json.loads(gh("api", f"repos/{R}/pulls/{n}"))["body"]
    print(n, "ok" if got.replace("\r", "").strip() == body.strip() else "DIFFERS")
def fill(s):
    for b, n in nums.items(): s = s.replace(f"@{b}@", str(n))
    return s
if sys.argv[1] == "create":
    assert gh("api", "user", "--jq", ".login") == "yschimke"
    for b, sha, _ in NEW:
        assert json.loads(gh("api", f"repos/yschimke/apksim/git/ref/heads/{b}"))["object"]["sha"] == sha, b
    for b, sha, title in NEW:
        p = find(b)
        if p: print("exists", b, p["number"], p["state"]); continue
        body = open(b + ".create.md").read()
        r = json.loads(gh("api", "-X", "POST", f"repos/{R}/pulls", "--input", "-", input=json.dumps(
            {"title": title, "head": f"yschimke:{b}", "base": "main", "body": body, "draft": False, "maintainer_can_modify": True})))
        print("opened", b, r["number"], r["html_url"])
nums = {b: (find(b) or {}).get("number") for b, _, _ in NEW}
print(nums)
if sys.argv[1] == "update":
    assert all(nums.values())
    for n in (1434, 1439, 1440, 1441):  # what they said before
        old = json.loads(gh("api", f"repos/{R}/pulls/{n}"))["body"] or ""
        if not os.path.exists(f"{n}.before.md"): open(f"{n}.before.md", "w").write(old)
    for b, n in nums.items(): put(n, fill(open(b + ".final.md").read()))
    for n in (1434, 1439): put(n, fill(open(f"{n}.final.md").read()))
    for n in (1440, 1441): put(n, fill(open(f"{n}.top.md").read()) + "\n" + open(f"{n}.before.md").read().replace("\r", ""))
if sys.argv[1] in ("show", "update"):
    for n in [*nums.values(), 1434, 1439, 1440, 1441]:
        p = json.loads(gh("api", f"repos/{R}/pulls/{n}"))
        print(n, p["state"], "draft" if p["draft"] else "ready", p["commits"], "commits", p["title"], "|", p["body"].split("\n")[0])
