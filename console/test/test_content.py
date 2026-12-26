"""Removing updates and extra content, with a pretend console folder. usage: test_content.py <program> <work folder>"""
import json, os, shutil, subprocess, sys, time, urllib.error, urllib.request
PROG, W = sys.argv[1], sys.argv[2]; bad = []; R = W + "/root"
def ok(n, c, m=""): print(("ok   " if c else "FAIL ") + n, "" if c else m); c or bad.append(n)
def call(b, head=True):
    r = urllib.request.Request("http://127.0.0.1:18798/api/uninstall", json.dumps(b).encode(), {"X-Payload-Hub": "1"} if head else {})
    try: return json.load(urllib.request.urlopen(r, timeout=10))
    except urllib.error.HTTPError as e: return json.load(e)
def make():
    shutil.rmtree(W, ignore_errors=True)
    for d in ("user/app/CUSA00001", "user/patch/CUSA00001", "user/addcont/CUSA00001/EP2", "user/addcont/CUSA00001/EP3", "mnt/ext1/user/patch/PPSA00002", "mnt/sandbox/NPXS40087_000"): os.makedirs(f"{R}/{d}"); open(f"{R}/{d}/x.pkg", "w").write("x")
def run(**env):
    p = subprocess.Popen([PROG], env=dict(os.environ, HUB_PORT="18798", HUB_DATA=W + "/data", HUB_ROOT=R, **env), stdout=subprocess.DEVNULL); time.sleep(.6); return p
make(); p = run(); at = lambda x: os.path.exists(f"{R}/{x}")
try:
    for t, k, d in (("../../etc", "patch", ""), ("CUSA0000", "patch", ""), ("NPXS40087", "patch", ""), ("CUSA00001", "game", ""), ("CUSA00001", "dlc", ""), ("CUSA00001", "dlc", "../EP2"), ("CUSA00001", "dlc", "A" * 17), ("CUSA00001", "", "")):
        ok(f"refuses {t} {k} {d}", call(dict(title=t, kind=k, dir=d)).get("error") == "invalid")
    ok("a web page cannot ask", not call(dict(title="CUSA00001", kind="patch"), False).get("ok") and at("user/patch/CUSA00001"))
    os.makedirs(R + "/mnt/sandbox/CUSA00001_000"); ok("not while the game is open", call(dict(title="CUSA00001", kind="patch")).get("error") == "running" and at("user/patch/CUSA00001")); os.rmdir(R + "/mnt/sandbox/CUSA00001_000")
    ok("one extra goes, the rest stays", call(dict(title="CUSA00001", kind="dlc", dir="EP2")).get("ok") and not at("user/addcont/CUSA00001/EP2") and at("user/addcont/CUSA00001/EP3") and at("user/patch/CUSA00001"))
    ok("the update goes, the game stays", call(dict(title="CUSA00001", kind="patch")).get("ok") and not at("user/patch/CUSA00001") and at("user/app/CUSA00001"))
    ok("nothing left to remove", call(dict(title="CUSA00001", kind="patch")).get("error") == "missing")
    ok("on another drive", call(dict(title="PPSA00002", kind="patch")).get("ok") and not at("mnt/ext1/user/patch/PPSA00002"))
finally: p.kill(); p.wait()
make(); p = run(HUB_UNINSTALL_ERROR="0x80990015")
try: ok("the system's refusal is told", call(dict(title="CUSA00001", kind="patch")).get("error") == "0x80990015")
finally: p.kill()
print("RESULT", "ALL OK" if not bad else bad)
