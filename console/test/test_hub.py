"""Runs the console program on the PC with real compressed files and a pretend installer.
usage: test_hub.py <program> <work folder> [folder with .rar sets made by rar.sh]"""
import http.server, json, os, shutil, struct, subprocess, sys, threading, time, urllib.request, zlib
PROG, W = sys.argv[1], sys.argv[2]
RAR = sys.argv[3] if len(sys.argv) > 3 else None
shutil.rmtree(W, ignore_errors=True); os.makedirs(W + "/in"); os.makedirs(W + "/homebrew")
PORT, NEX = 18796, 19090
bad = []; log = []; items = []; fail = set(); hold = threading.Event(); hold.set()

def sfo(**kv):
    keys, data, idx = b"", b"", b""
    for k in sorted(kv):
        v = kv[k].encode() + b"\0"
        idx += struct.pack("<HHIII", len(keys), 0x0204, len(v), len(v), len(data)); keys += k.encode() + b"\0"; data += v
    ko = 20 + len(idx)
    return struct.pack("<IIIII", 0x46535000, 0x101, ko, ko + len(keys), len(kv)) + idx + keys + data
def pkg(title, tid, cat, ver, extra="GAME000000000000", size=300000):
    p = sfo(TITLE=title, CATEGORY=cat, APP_VER=ver)
    h = bytearray(0x100); h[0:4] = b"\x7fCNT"; struct.pack_into(">I", h, 0x10, 1); struct.pack_into(">I", h, 0x18, 0x100)
    h[0x40:0x64] = f"UP0000-{tid}_00-{extra}".encode()
    t = struct.pack(">IIIIII", 0x1000, 0, 0, 0, 0x200, len(p)) + bytes(8)
    b = bytes(h) + t.ljust(0x100, b"\0") + p
    return b + os.urandom(size)

class Nex(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, o):
        b = json.dumps(o).encode(); self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        if self.path != "/state": self.send_error(404); return
        for i in items:
            if i["state"] == "installing" and hold.is_set():
                i["pct"] += 50
                if i["pct"] >= 100: i["state"] = "error" if any(f in i["target"] for f in fail) else "done"; i["msg"] = "0x80B21106" if i["state"] == "error" else ""
        self.out({"items": items})
    def do_POST(self):
        t = json.loads(self.rfile.read(int(self.headers["Content-Length"])))["target"]
        if any(i["state"] == "installing" for i in items): bad.append("two installations at once")
        if not os.path.isfile(t): bad.append("installer got a missing file " + t)
        log.append(os.path.basename(t)); items.append(dict(id=len(items) + 1, target=t, state="installing", pct=0, msg="")); self.out({"ok": True})
srv = http.server.ThreadingHTTPServer(("127.0.0.1", NEX), Nex); threading.Thread(target=srv.serve_forever, daemon=True).start()
env = dict(os.environ, HUB_PORT=str(PORT), HUB_DATA=W + "/data", HUB_TEST_ROOT=W, HUB_PORT_9090=str(NEX), HUB_PORT_8844="1", HUB_PORT_12800="1")
def run(): 
    p = subprocess.Popen([PROG], env=env, stdout=open(W + "/out.txt", "a"), stderr=subprocess.STDOUT)
    for _ in range(60):
        try:
            if call("/api/status")["pid"] == p.pid: return p
        except Exception: pass
        time.sleep(.1)
    raise SystemExit("did not start")
def call(path, body=None, header=True):
    r = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", None if body is None else json.dumps(body).encode(), {"X-Payload-Hub": "1"} if header else {})
    try: return json.load(urllib.request.urlopen(r, timeout=20))
    except urllib.error.HTTPError as e: return json.loads(e.read())
def job(i): return next((j for j in call("/api/jobs")["jobs"] if j["id"] == i), None)
def wait(i, states=("done", "failed", "password", "canceled")):
    for _ in range(200):
        j = job(i)
        if j["state"] in states: return j
        time.sleep(.1)
    bad.append("too long"); print("TOO LONG", json.dumps(j)); return j
def ok(name, cond, more=""):
    print(("ok   " if cond else "FAIL ") + name, "" if cond else more); 
    if not cond: bad.append(name)
def d(n): p = f"{W}/in/{n}"; os.makedirs(p, exist_ok=True); return p
def put(p, b): os.makedirs(os.path.dirname(p), exist_ok=True); open(p, "wb").write(b)
def z(*a, cwd): subprocess.run(["7z", "a", "-bd", *a], cwd=cwd, check=True, stdout=subprocess.DEVNULL)
def order(files, first=None, **k):
    log.clear(); r = call("/api/jobs", dict(name="t", dest=W + "/homebrew", installer="NEXHEN", clean=True, sets=[dict(first=first or files[0], parts=files)] if files else [], **k)); return r
def left(p): return sorted(os.listdir(p))
def only(n, ext=""): return sorted(f"{d(n)}/{f}" for f in left(d(n)) if ext in f)
def workdir(): return left(W + "/data/work")
p = run()
try:
    # game, two updates and an extra, in the worst order, inside a parted and locked 7z
    x = d("src1"); put(x + "/a extra.pkg", pkg("Extra", "CUSA00001", "ac", "01.00", "DLC0000000000000")); put(x + "/b new.pkg", pkg("Game", "CUSA00001", "gp", "01.10")); put(x + "/c old.pkg", pkg("Game", "CUSA00001", "gp", "01.02")); put(x + "/sub/z game.pkg", pkg("Game", "CUSA00001", "gd", "01.00"))
    z("-psenha ção", "-mhe=on", "-v200k", d("one") + "/g.7z", ".", cwd=x)
    f = only("one"); r = order(f, passwords=["x", "wrong", "senha ção"]); j = wait(r["id"])
    ok("parted 7z, locked names, right order", j["state"] == "done" and log == ["z game.pkg", "c old.pkg", "b new.pkg", "a extra.pkg"], json.dumps(j) + str(log)); ok("parts deleted after success", not only("one")); ok("nothing left in the work folder", not workdir(), workdir())
    ok("passwords never written", "senha" not in open(W + "/data/jobs.json").read())
    # password asked, wrong one, right one
    z("-pabc", "-tzip", "-mem=AES256", d("two") + "/g.zip", ".", cwd=x)
    r = order(only("two"), passwords=["no"]); j = wait(r["id"]); ok("asks for the password", j["state"] == "password" and j["arg"] == "g.zip" and not log, json.dumps(j))
    call("/api/password", dict(id=r["id"], password="nope")); time.sleep(.5); ok("still asks after a wrong one", wait(r["id"])["state"] == "password")
    call("/api/password", dict(id=r["id"], password="abc")); time.sleep(.2); j = wait(r["id"]); ok("goes on with the right one", j["state"] == "done" and len(log) == 4, json.dumps(j))
    # old zip lock, where a wrong password passes the first check now and then
    z("-pabc", "-tzip", "-mem=ZipCrypto", "-mx0", d("zc") + "/g.zip", "c old.pkg", cwd=x)
    r = order(only("zc"), passwords=[f"w{i}" for i in range(400)] + ["abc"]); j = wait(r["id"]); ok("ZipCrypto with 400 wrong passwords", j["state"] == "done", json.dumps(j))
    # stored, locked and bigger than what is tried
    y = d("src2"); put(y + "/big.pkg", pkg("Big", "CUSA00002", "gd", "01.00", size=90 << 20)); z("-pabc", "-mx0", d("big") + "/g.7z", ".", cwd=y)
    r = order(only("big"), passwords=["bad", "abc"]); j = wait(r["id"]); ok("large stored file, wrong password first", j["state"] == "done", json.dumps(j))
    # zip parts of both kinds
    subprocess.run(["zip", "-q", "-r", "-s", "128k", d("sp") + "/g.zip", "."], cwd=x, check=True)
    f = only("sp"); r = order(f, first=d("sp") + "/g.zip"); j = wait(r["id"]); ok(f"zip with .z01 ({len(f)} parts)", j["state"] == "done" and not only("sp"), json.dumps(j))
    z("-tzip", "-v200k", d("zn") + "/g.zip", ".", cwd=x); f = only("zn"); r = order(f); j = wait(r["id"]); ok("zip.001", j["state"] == "done", json.dumps(j))
    # a missing part, in the middle and at the end
    for n, k in (("m1", 2), ("m2", -1)):
        z("-v200k", d(n) + "/g.7z", ".", cwd=x); os.remove(only(n)[k]); f = only(n); r = order(f); j = wait(r["id"]); ok("missing part " + n, j["state"] == "failed" and j["error"] in ("missing_part", "damaged", "not_archive") and only(n) == f and not log, json.dumps(j)); print("       ->", j["error"]); call("/api/remove", dict(id=r["id"]))
    # the same with a password: it must not ask for another one
    for n, a in (("m3", ("-pabc",)), ("m4", ("-pabc", "-mhe=on"))):
        for k in (1, -1):
            m = f"{n}{k}"; z("-v200k", *a, d(m) + "/g.7z", ".", cwd=x); os.remove(only(m)[k]); f = only(m); r = order(f, passwords=["abc"]); j = wait(r["id"]); ok(f"missing part with password {m}", j["state"] == "failed" and j["error"] == "missing_part" and only(m) == f, json.dumps(j)); call("/api/remove", dict(id=r["id"]))
    # damaged data
    z(d("dm") + "/g.7z", ".", cwd=x); f = only("dm"); b = bytearray(open(f[0], "rb").read()); b[len(b) // 2] ^= 255; put(f[0], bytes(b))
    r = order(f); j = wait(r["id"]); ok("damaged file is refused and kept", j["error"] == "damaged" and only("dm") == f and not log, json.dumps(j)); call("/api/remove", dict(id=r["id"])); ok("removing cleans the work folder", not workdir())
    # damaged behind the right password: it must not ask for another one
    z("-pabc", "-mhe=on", d("dl") + "/g.7z", ".", cwd=x); f = only("dl"); b = bytearray(open(f[0], "rb").read()); b[len(b) // 2] ^= 255; put(f[0], bytes(b))
    r = order(f, passwords=["bad"]); j = wait(r["id"]); ok("damaged and locked: a wrong password is still a password", j["state"] == "password", json.dumps(j))
    call("/api/password", dict(id=r["id"], password="abc")); time.sleep(.2); j = wait(r["id"]); ok("damaged and locked: the right one says damaged", j["state"] == "failed" and j["error"] == "damaged" and only("dl") == f and not log, json.dumps(j)); call("/api/remove", dict(id=r["id"]))
    # one inside another, with tar.gz too
    n = d("src3"); z("-pabc", "-v300k", n + "/in.7z", ".", cwd=x); z("-pabc", d("nest") + "/out.7z", ".", cwd=n); r = order(only("nest"), passwords=["abc"]); j = wait(r["id"]); ok("compressed inside compressed", j["state"] == "done" and len(log) == 4, json.dumps(j))
    subprocess.run(["tar", "czf", d("tgz") + "/g.tar.gz", "."], cwd=x, check=True); r = order(only("tgz")); j = wait(r["id"]); ok("tar.gz", j["state"] == "done" and len(log) == 4, json.dumps(j))
    # a game folder, with a zip that belongs to it
    g = d("src4"); put(g + "/site/My Game/eboot.bin", b"e" * 1000); put(g + "/site/My Game/sce_sys/param.json", b"{}"); put(g + "/site/My Game/data/a.zip", b"not a zip"); put(g + "/site/readme.txt", b"hi")
    z(d("gm") + "/My Game v1.7z", ".", cwd=g); r = order(only("gm")); j = wait(r["id"]); ok("game folder", j["state"] == "done" and os.path.isfile(W + "/homebrew/My Game v1/data/a.zip"), json.dumps(j) + str(left(W + "/homebrew")))
    # the game fails: its update and extra wait, the other game goes on, nothing is deleted
    put(x + "/other.pkg", pkg("Other", "CUSA00009", "gd", "01.00")); z(d("fl") + "/g.7z", ".", cwd=x); f = only("fl"); fail.add("z game"); r = order(f); j = wait(r["id"])
    st = {q["path"].split("/")[-1]: q["state"] for q in j["pkgs"]}; ok("failed game stops only itself", j["error"] == "install" and st["z game.pkg"] == "failed" and st["a extra.pkg"] == "skipped" and st["other.pkg"] == "done" and only("fl") == f, json.dumps(st))
    fail.clear(); log.clear(); call("/api/retry", dict(id=r["id"])); time.sleep(.3); j = wait(r["id"]); ok("trying again installs only what is missing", j["state"] == "done" and log == ["z game.pkg", "c old.pkg", "b new.pkg", "a extra.pkg"] and not only("fl"), json.dumps(j) + str(log)); os.remove(x + "/other.pkg")
    # game on its own and update compressed
    put(d("mix") + "/game.pkg", pkg("Game", "CUSA00001", "gd", "01.00")); z(d("mix") + "/u.7z", "c old.pkg", cwd=x); r = order([d("mix") + "/u.7z"], pkgs=[d("mix") + "/game.pkg"]); j = wait(r["id"]); ok("loose package with compressed update", log == ["game.pkg", "c old.pkg"] and not only("mix"), json.dumps(j))
    # the same packages in two files, and once more loose
    z(d("dup") + "/a.7z", ".", cwd=x); z("-tzip", d("dup") + "/b.zip", ".", cwd=x); shutil.copy(x + "/c old.pkg", d("dup") + "/loose.pkg"); log.clear()
    r = call("/api/jobs", dict(name="t", dest=W + "/homebrew", installer="NEXHEN", clean=True, sets=[dict(first=q, parts=[q]) for q in only("dup") if not q.endswith("pkg")], pkgs=[d("dup") + "/loose.pkg"])); j = wait(r["id"]); ok("repeated packages go in once", j["state"] == "done" and len(log) == 4 and "loose.pkg" in log and not only("dup"), json.dumps(j) + str(log))
    # cancel and power loss
    hold.clear(); z(d("pw") + "/g.7z", ".", cwd=x); f = only("pw"); r = order(f); wait(r["id"], ("running",)); time.sleep(1.5); p.kill(); p.wait(); hold.set(); items.clear(); p = run(); j = job(r["id"]); ok("after a power loss it stops and keeps the files", j["state"] == "failed" and j["error"] == "interrupted" and only("pw") == f, json.dumps(j))
    log.clear(); call("/api/retry", dict(id=r["id"])); time.sleep(.3); j = wait(r["id"]); ok("and goes on from there", j["state"] == "done" and len(log) == 4, json.dumps(j))
    # escape attempts and orders from outside
    import zipfile
    with zipfile.ZipFile(d("ev") + "/e.zip", "w") as q: q.writestr("../../../../evil.txt", "x"); q.writestr("/abs.txt", "x"); i = zipfile.ZipInfo("link"); i.external_attr = 0o120777 << 16; q.writestr(i, "/etc/passwd")
    r = order(only("ev")); j = wait(r["id"]); res = j["results"]; ok("cannot write outside its folder", j["state"] == "done" and not os.path.exists(W + "/evil.txt") and sorted(left(res[0])) == ["abs.txt", "evil.txt"], json.dumps(j) + str(left(res[0]) if res else ""))
    ok("system folders refused", order(["/etc/passwd"]).get("error") == "path" and call("/api/jobs", dict(dest="/system", sets=[])).get("error") == "dest")
    ok("orders without the header refused", call("/api/cancel", dict(id="1"), header=False)["ok"] is False)
    if RAR:
        for n in sorted(os.listdir(RAR)):
            t = d("rar-" + n); [shutil.copy(f"{RAR}/{n}/{q}", t) for q in os.listdir(f"{RAR}/{n}")]
            f = only("rar-" + n); first = next((q for q in f if q.endswith(("part1.rar", "part01.rar"))), None) or next(q for q in f if q.endswith(".rar"))
            if len(f) > 2:
                hole = sorted(q for q in f if q != first)[1]; shutil.move(hole, W + "/hole"); g = only("rar-" + n); r = order(g, first=first, passwords=["bad", "abc"]); j = wait(r["id"])
                ok(f"rar {n} without {os.path.basename(hole)}", j["state"] == "failed" and j["error"] == "missing_part" and j["arg"] == os.path.basename(hole) and only("rar-" + n) == g, json.dumps(j)); call("/api/remove", dict(id=r["id"])); shutil.move(W + "/hole", hole); log.clear()
            r = order(f, first=first, passwords=["bad", "abc"]); j = wait(r["id"]); ok(f"rar {n} ({len(f)} parts)", j["state"] == "done" and len(log) == 4 and not only("rar-" + n), json.dumps(j) + str(log))
    ok("a second copy takes over when idle", run() and call("/api/status")["app"] == "payloadhub")
finally:
    try: call("/api/quit", {})
    except Exception: pass
    p.poll() is None and p.kill()
print("\nRESULT", "ALL OK" if not bad else bad); sys.exit(bool(bad))
