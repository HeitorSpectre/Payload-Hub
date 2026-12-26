"""OnionHEN and HyperHEN (packages in their own folder, progress as a stream) and etaHEN (no word about the end).
usage: test_staged.py <program> <work folder>. Needs /data/OnionHEN to be writable, so it is run with a private /data."""
import http.server, json, os, shutil, socket, subprocess, sys, threading, time, urllib.parse, urllib.request
PROG, W = sys.argv[1], sys.argv[2]; shutil.rmtree(W, ignore_errors=True); os.makedirs(W); got = []; bad = []; phase = ["complete"]
def ok(n, c, m=""): print(("ok   " if c else "FAIL ") + n, "" if c else m); c or bad.append(n)
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, o): b = json.dumps(o).encode(); self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        if self.path == "/ping": self.out({"name": "pkg-server"})
        elif self.path == "/api/stream":
            self.send_response(200); self.end_headers()
            for e in ({"cid": "OTHER", "phase": "complete"}, {"cid": "ID1", "phase": "installing"}, {"cid": "ID1", "phase": phase[0], "error": "0x1"}): self.wfile.write(b"data: " + json.dumps(e).encode() + b"\n\n"); time.sleep(.2)
        else: self.send_error(404)
    def do_POST(self):
        q = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(self.path).query)); got.append(q); f = "/data/OnionHEN/pkgs/" + q["name"]
        self.out({"ok": os.path.getsize(f) == int(q["total"]), "content_id": "ID1"})
def web(p): s = http.server.ThreadingHTTPServer(("127.0.0.1", p), H); threading.Thread(target=s.serve_forever, daemon=True).start(); return s
def call(p, b=None): return json.load(urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:18797" + p, None if b is None else json.dumps(b).encode(), {"X-Payload-Hub": "1"}), timeout=20))
def job(name, by):
    os.makedirs(W + "/s", exist_ok=True); open(W + "/s/My Game (v1).pkg", "wb").write(b"\x7fCNT" + bytes(5000)); a = f"{W}/{name}.7z"; subprocess.run(["7z", "a", "-bd", a, "."], cwd=W + "/s", stdout=subprocess.DEVNULL, check=True)
    i = call("/api/jobs", dict(name=name, dest=W + "/h", installer=by, clean=True, sets=[dict(first=a, parts=[a])]))["id"]
    for _ in range(100):
        j = next(x for x in call("/api/jobs")["jobs"] if x["id"] == i)
        if j["state"] not in ("queued", "running"): return j, os.path.exists(a)
        time.sleep(.1)
os.makedirs("/data/OnionHEN", exist_ok=True); s = web(19091); web(19092)
p = subprocess.Popen([PROG], env=dict(os.environ, HUB_PORT="18797", HUB_DATA=W + "/data", HUB_TEST_ROOT=W, HUB_PORT_9090="19091", HUB_PORT_8844="1", HUB_PORT_12800="19092"), stdout=subprocess.DEVNULL); time.sleep(.5)
try:
    ok("found by its folder", call("/api/status")["installers"] == ["ONIONHEN"], str(call("/api/status")))
    j, left = job("a", "ONIONHEN"); ok("installs with a plain name", j["state"] == "done" and got[0]["name"] == "My_Game__v1_.pkg", json.dumps(j) + str(got)); ok("keeps the files and says so", left and j["kept"] and os.path.exists("/data/OnionHEN/pkgs/My_Game__v1_.pkg"))
    phase[0] = "failed"; j, left = job("b", "ONIONHEN"); ok("refusal is told", j["error"] == "install" and j["pkgs"][0]["error"] == "0x1" and left, json.dumps(j))
    s.shutdown(); s.server_close()
    e = socket.socket(); e.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); e.bind(("127.0.0.1", 19091)); e.listen(8)
    def eta():
        while True:
            c, _ = e.accept(); c.settimeout(1)
            try: d = c.recv(4096)
            except OSError: d = b""
            if d.startswith(b"{"): got.append(json.loads(d)); c.sendall(b'{"res":"0"}')
            c.close()
    threading.Thread(target=eta, daemon=True).start()
    j, left = job("c", "ETAHEN"); ok("etaHEN: handed over, nothing deleted", j["state"] == "done" and j["pkgs"][0]["state"] == "handed" and j["kept"] and left and os.path.exists(got[-1]["url"]), json.dumps(j))
finally: p.kill()
print("RESULT", "ALL OK" if not bad else bad)
