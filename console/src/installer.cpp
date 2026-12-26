#include "installer.h"
#include "files.h"
#include "json.h"
#include <algorithm>
#include <arpa/inet.h>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

namespace {
int port(const char *name, int usual) { const char *v = getenv(name); return v ? atoi(v) : usual; }
int web() { return port("HUB_PORT_9090", 9090); }
int managerPort() { return port("HUB_PORT_8844", 8844); }
int streamPort() { return port("HUB_PORT_12800", 12800); }

int dial(int port, int seconds) {
  int s = socket(AF_INET, SOCK_STREAM, 0);
  if (s < 0) return -1;
  timeval t{seconds, 0};
  setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &t, sizeof t);
  setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, &t, sizeof t);
  sockaddr_in a;
  memset(&a, 0, sizeof a);
  a.sin_family = AF_INET; a.sin_port = htons((uint16_t)port); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  if (connect(s, (sockaddr *)&a, sizeof a)) { close(s); return -1; }
  return s;
}
bool sendAll(int s, const std::string &d) { size_t n = 0; while (n < d.size()) { ssize_t r = send(s, d.data() + n, d.size() - n, MSG_NOSIGNAL); if (r <= 0) return false; n += (size_t)r; } return true; }

std::string unchunk(const std::string &b) {
  std::string r; size_t i = 0;
  while (i < b.size()) { size_t e = b.find("\r\n", i); if (e == std::string::npos) break; size_t n = strtoul(b.c_str() + i, nullptr, 16); if (!n || e + 2 + n > b.size()) break; r.append(b, e + 2, n); i = e + 2 + n + 2; }
  return r;
}
std::string enc(const std::string &s) { std::string r; char b[4]; for (unsigned char c : s) if (isalnum(c) || strchr("-_.~", c)) r += (char)c; else { snprintf(b, sizeof b, "%%%02X", c); r += b; } return r; }
bool listens(int p) { int s = dial(p, 4); if (s < 0) return false; close(s); return true; }
bool staged(const std::string &by) { return by == "ONIONHEN" || by == "HYPERHEN"; }

bool json(const Answer &a, Json &j) { return a.status == 200 && Json::parse(a.body, j); }
std::string reason(const Answer &a) { Json j; std::string t = Json::parse(a.body, j) ? j["error"].text() : ""; if (t.empty()) t = a.body.substr(0, 200); return t.empty() ? std::to_string(a.status) : t; }

/** The PS5 refuses to install from /data (0x80B2150F) and takes the same folder as /user/data. nexHEN and etaHEN pass on the path as it comes. */
std::string systemPath(const std::string &p) { return p.compare(0, 6, "/data/") ? p : "/user" + p; }

/** The newest request of nexHEN or PKG Manager for this package. */
bool status(const std::string &by, const std::string &path, Json &out, bool &answered) {
  Json j;
  bool m = by == "PKG_MANAGER";
  answered = json(m ? http(managerPort(), "GET", "/api/queue", "", "", 10) : http(web(), "GET", "/state", "", "", 10), j) && j[m ? "jobs" : "items"].type == Json::ARR;
  if (!answered) return false;
  bool found = false;
  for (auto &i : j[m ? "jobs" : "items"].a) if (i[m ? "path" : "target"].text() == (m ? path : systemPath(path)) && (!found || i["id"].n > out["id"].n)) { out = i; found = true; }
  return found;
}

/** Follows OnionHEN or HyperHEN. 1 done, 0 lost sight of it, -1 failed. */
int follow(const std::string &id, std::string &error, const std::function<bool()> &tick) {
  int s = dial(streamPort(), 2);
  if (s < 0) return 0;
  sendAll(s, "GET /api/stream HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/event-stream\r\n\r\n");
  std::string b; char c[4096]; int idle = 0, quiet = 0, r = 0;
  while (true) {
    if (!tick()) break;
    ssize_t n = recv(s, c, sizeof c, 0);
    if (n == 0) break;
    if (n < 0) { if (++quiet > 10) break; continue; }
    quiet = 0;
    b.append(c, (size_t)n);
    size_t e; bool end = false;
    while (!end && (e = b.find('\n')) != std::string::npos) {
      std::string l = b.substr(0, e); b.erase(0, e + 1);
      Json j;
      if (l.compare(0, 5, "data:")) continue;
      while (!l.empty() && l.back() == '\r') l.pop_back();
      if (!Json::parse(l.substr(5), j)) continue;
      std::string cid = j["cid"].text(), ph = j["phase"].text();
      bool other = !cid.empty() && cid != id;
      if (ph == "complete") { if (!other) { r = 1; end = true; } }
      else if (ph == "error" || ph == "failed") { if (!other) { error = j["error"].text(); r = -1; end = true; } }
      else if (ph == "idle") { if (++idle > 40) end = true; }
      else idle = 0;
    }
    if (end) break;
  }
  close(s);
  return r;
}
}

Answer http(int port, const std::string &method, const std::string &path, const std::string &body, const std::string &type, int seconds) {
  Answer a;
  int s = dial(port, seconds);
  if (s < 0) return a;
  std::string q = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\nX-Payload-Hub: 1\r\n";
  if (method == "POST") q += (type.empty() ? "" : "Content-Type: " + type + "\r\n") + "Content-Length: " + std::to_string(body.size()) + "\r\n";
  std::string all;
  if (sendAll(s, q + "\r\n" + body)) {
    char c[16384]; ssize_t n; size_t want = std::string::npos;
    while (all.size() < (8u << 20) && (n = recv(s, c, sizeof c, 0)) > 0) {
      all.append(c, (size_t)n);
      size_t h = all.find("\r\n\r\n");
      if (h == std::string::npos) continue;
      if (want == std::string::npos) { std::string low = files::lower(all.substr(0, h)); size_t l = low.find("\r\ncontent-length:"); if (l != std::string::npos) want = h + 4 + strtoul(low.c_str() + l + 17, nullptr, 10); }
      if (want != std::string::npos && all.size() >= want) break;
    }
  }
  close(s);
  size_t h = all.find("\r\n\r\n");
  if (h == std::string::npos || all.compare(0, 5, "HTTP/") || all.size() < 12) return a;
  a.status = atoi(all.c_str() + 9);
  a.body = all.substr(h + 4);
  if (files::lower(all.substr(0, h)).find("transfer-encoding: chunked") != std::string::npos) a.body = unchunk(a.body);
  return a;
}

namespace installer {
std::vector<std::string> find() {
  std::vector<std::string> r;
  Json j;
  bool here = listens(web());
  if (here && json(http(web(), "GET", "/state", "", "", 5), j) && j["items"].type == Json::ARR) { r.push_back("NEXHEN"); here = false; }
  if (listens(managerPort()) && json(http(managerPort(), "GET", "/api/queue", "", "", 5), j) && j["jobs"].type == Json::ARR) r.push_back("PKG_MANAGER");
  if (!here) return r;
  if (json(http(web(), "GET", "/ping", "", "", 5), j) && j["name"].text() == "pkg-server") {
    bool o = files::isDir("/data/OnionHEN"), h = files::isDir("/data/HyperHEN");
    if (o || !h) r.push_back("ONIONHEN");
    if (h || !o) r.push_back("HYPERHEN");
  } else if (!http(web(), "GET", "/", "", "", 3).status) r.push_back("ETAHEN");
  return r;
}

bool sure(const std::string &by) { return by == "NEXHEN" || by == "PKG_MANAGER"; }

void install(const std::string &by, Pkg &p, const std::function<bool()> &tick) {
  auto fail = [&](const std::string &e) { p.state = "failed"; p.error = e.empty() ? "?" : e; };
  p.state = "installing"; p.percent = 0; p.error.clear();
  tick();
  if (by == "ETAHEN") {
    int s = dial(web(), 60);
    if (s < 0) return fail("no_installer");
    char c[1024]; ssize_t n = 0;
    if (sendAll(s, Json::obj().set("url", systemPath(p.path)).dump())) n = recv(s, c, sizeof c, 0);
    close(s);
    Json j;
    if (n <= 0 || !Json::parse(std::string(c, (size_t)n), j)) return fail("no_answer");
    std::string r = j["res"].text();
    if (r != "0") return fail(r);
    p.state = "handed";
    return;
  }
  if (staged(by)) {
    // they only take packages from their own folder, with a plain name
    std::string dir = by == "ONIONHEN" ? "/data/OnionHEN/pkgs" : "/data/HyperHEN/pkgs", n = files::name(p.path);
    if (files::parent(p.path) != dir) {
      if (p.original && p.path.find("/PayloadHub/inbox/") == std::string::npos) return fail("wrong_folder");
      std::string plain;
      for (char c : n.substr(0, n.size() > 4 ? n.size() - 4 : 0)) plain += isalnum((unsigned char)c) || strchr("_-", c) ? c : '_';
      plain = plain.substr(0, 80);
      if (plain.empty()) plain = "package";
      std::string to = dir + "/" + plain + ".pkg";
      for (int i = 2; files::exists(to); i++) to = dir + "/" + plain + "-" + std::to_string(i) + ".pkg";
      if (!files::mkdirs(dir) || !files::move(p.path, to)) return fail("move");
      p.path = to;
    }
    std::string z = std::to_string(p.size);
    Answer a = http(web(), "POST", "/install?name=" + enc(files::name(p.path)) + "&offset=" + z + "&total=" + z + "&finalize=1", "", "", 120);
    Json j;
    if (!json(a, j) || j["ok"].text() != "true") return fail(a.status ? reason(a) : "no_installer");
    std::string id = j["content_id"].text(), e;
    int r = id.empty() ? 0 : follow(id, e, tick);
    if (r < 0) return fail(e);
    p.state = r > 0 ? "done" : "handed";
    if (r > 0) p.percent = 100;
    return;
  }
  bool m = by == "PKG_MANAGER", answered;
  Json before, now;
  double old = status(by, p.path, before, answered) ? before["id"].n : -1;
  Answer a = http(m ? managerPort() : web(), "POST", "/api/install", Json::obj().set(m ? "path" : "target", m ? p.path : systemPath(p.path)).dump(), "application/json", 30);
  Json j;
  if (!a.status) return fail("no_installer");
  if (a.status / 100 != 2) return fail(reason(a));
  if (m && (!Json::parse(a.body, j) || j["success"].text() != "true")) return fail(reason(a));
  time_t seen = time(nullptr);
  while (true) {
    if (!tick()) { p.state = "handed"; return; }
    now = Json();
    bool found = status(by, p.path, now, answered) && (now["id"].n > old || !m); // nexHEN keeps the number of a package that it already knows
    if (found) {
      seen = time(nullptr);
      std::string s = now["state"].text();
      p.percent = std::max(0, std::min(100, (int)now[m ? "progress" : "pct"].n));
      if (s == "done" || s == "completed") { p.state = "done"; p.percent = 100; return; }
      if (s == "submitted") { p.state = "handed"; return; }
      if (s == "error" || s == "failed" || s == "blocked" || s == "canceled" || s == "aborted") return fail(now[m ? "error" : "msg"].text());
    } else if (time(nullptr) - seen > (answered ? 30 : 300)) return fail(answered ? "lost" : "no_answer");
    usleep(1500000);
  }
}
}
