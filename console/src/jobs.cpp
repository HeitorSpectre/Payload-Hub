#include "jobs.h"
#include "archive.h"
#include "files.h"
#include "installer.h"
#include "pkg.h"
#include <algorithm>
#include <cstdlib>
#include <ctime>
#include <memory>
#include <mutex>
#include <pthread.h>
#include <unistd.h>

namespace {
struct Set { std::string first; std::vector<std::string> parts; bool done = false; };
struct Job {
  std::string id, name, dest, by;
  Json notes; // what the console says on the screen, in the language of the app
  std::vector<Set> sets;
  std::vector<Pkg> pkgs;
  std::vector<std::string> passwords, results;
  bool clean = true, early = false, read = false, cancel = false, kept = false;
  std::string state = "queued", stage, current, error, arg, used;
  uint64_t done = 0, total = 0;
};
using P = std::shared_ptr<Job>;
struct Stop { std::string error, arg; };
struct Locked { std::string name; };

std::mutex lock;
std::vector<P> all;
std::string home;
long counter = 0;

Json shown(const Job &j) {
  Json r = Json::obj(), sets = Json::arr(), pkgs = Json::arr(), res = Json::arr();
  for (auto &s : j.sets) { Json p = Json::arr(); for (auto &x : s.parts) p.a.push_back(x); sets.a.push_back(Json::obj().set("first", s.first).set("parts", p).set("done", s.done)); }
  for (auto &p : j.pkgs) pkgs.a.push_back(Json::obj().set("path", p.path).set("title", p.title).set("id", p.id).set("titleId", p.titleId).set("version", p.version).set("console", p.console).set("kind", (int)p.kind).set("size", (long long)p.size).set("state", p.state).set("percent", p.percent).set("error", p.error).set("original", p.original));
  for (auto &x : j.results) res.a.push_back(x);
  return r.set("id", j.id).set("name", j.name).set("dest", j.dest).set("installer", j.by).set("clean", j.clean).set("early", j.early).set("read", j.read).set("kept", j.kept).set("state", j.state).set("stage", j.stage).set("current", j.current)
    .set("error", j.error).set("arg", j.arg).set("done", (unsigned long long)j.done).set("total", (unsigned long long)j.total).set("sets", sets).set("pkgs", pkgs).set("results", res).set("notes", j.notes);
}

/** Passwords never touch the disk of the console, so they are not here. Call it with the lock held. */
void save() { Json a = Json::arr(); for (auto &j : all) a.a.push_back(shown(*j)); files::save(home + "/jobs.json", Json::obj().set("counter", (long long)counter).set("jobs", a).dump()); }
template <class F> void change(F f) { std::lock_guard<std::mutex> g(lock); f(); save(); }

std::string work(const Job &j) { return (j.dest.compare(0, 6, "/data/") == 0 || j.dest.compare(0, home.size(), home) == 0 ? home + "/work/" : j.dest + "/.payloadhub/") + j.id; }

bool game(const std::string &d) { return files::size(d + "/eboot.bin") >= 0 && (files::exists(d + "/sce_sys/param.json") || files::exists(d + "/sce_sys/param.sfo")); }

struct Found { std::vector<std::string> pkgs, games, archives; bool other = false; };
void look(const std::string &dir, Found &f, int depth) {
  if (depth > 12) return;
  if (game(dir)) { f.games.push_back(dir); return; }
  for (auto &i : files::list(dir)) {
    std::string p = files::join(dir, i.name);
    if (i.link) continue;
    if (i.dir) look(p, f, depth + 1);
    else if (files::ends(i.name, ".pkg")) f.pkgs.push_back(p);
    else if (archive::opens(i.name)) f.archives.push_back(p);
    else f.other = true;
  }
}

void stopIfAsked(const P &j) { std::lock_guard<std::mutex> g(lock); if (j->cancel) throw Stop{"canceled", ""}; }

/** Extracts one set into [dir], with the first password that opens it. */
void unpack(const P &j, const std::string &first, const std::string &dir) {
  std::string name = files::name(first), good;
  std::vector<std::string> tries{""};
  {
    std::lock_guard<std::mutex> g(lock);
    j->stage = "checking"; j->current = name; j->done = 0; j->total = 0;
    if (!j->used.empty()) tries.push_back(j->used);
    tries.insert(tries.end(), j->passwords.begin(), j->passwords.end());
  }
  auto alive = [&] { std::lock_guard<std::mutex> g(lock); return !j->cancel; };
  bool locked = false;
  for (size_t i = 0; i < tries.size(); i++) {
    if (i && (!locked || tries[i].empty() || std::find(tries.begin(), tries.begin() + (long)i, tries[i]) != tries.begin() + (long)i)) continue;
    archive::Info info;
    archive::Result r = archive::check(first, tries[i], info, alive);
    if (r == archive::PASSWORD || r == archive::WRONG) { locked = true; continue; }
    if (r != archive::OK) throw Stop{archive::code(r), info.missing.empty() ? name : info.missing};
    // what comes out stays next to its source until the end, and the installer needs room for the biggest package too
    int64_t room = files::freeSpace(files::parent(dir));
    if (room >= 0 && info.unpacked + info.largest + (256ull << 20) > (uint64_t)room) throw Stop{"space", std::to_string(info.unpacked + info.largest + (256ull << 20)) + "/" + std::to_string(room)};
    files::removeAll(dir);
    { std::lock_guard<std::mutex> g(lock); j->stage = "extracting"; j->total = info.sizeKnown ? info.unpacked : 0; j->done = 0; }
    r = archive::extract(first, tries[i], dir, info.proven, [&](uint64_t d, uint64_t t, const std::string &) { std::lock_guard<std::mutex> g(lock); j->done = d; if (t) j->total = t; return !j->cancel; });
    if (r == archive::OK) { std::lock_guard<std::mutex> g(lock); if (!tries[i].empty()) j->used = tries[i]; return; }
    files::removeAll(dir);
    if (r == archive::WRONG || r == archive::PASSWORD) { locked = true; continue; }
    throw Stop{archive::code(r), name};
  }
  throw Locked{name};
}

void erase(const std::vector<std::string> &paths) { for (auto &p : paths) if (files::size(p) >= 0) unlink(p.c_str()); }

/** Compressed files that came inside others. They are our own copies, so they go away as soon as they are open. */
void inside(const P &j, const std::string &dir, int depth) {
  if (depth > 4) return;
  Found f;
  look(dir, f, 0);
  int n = 0;
  for (auto &a : f.archives) {
    std::string to = files::freeName(files::join(files::parent(a), "~" + std::to_string(++n)));
    unpack(j, a, to);
    erase(archive::parts(a));
    inside(j, to, depth + 1);
  }
}

/** A folder without the wrappers that hold only another folder. */
std::string core(std::string d) { while (true) { auto l = files::list(d); if (l.size() != 1 || !l[0].dir || l[0].link) return d; d = files::join(d, l[0].name); } }

std::string plain(const std::string &s) { std::string r; for (char c : s) r += c == '/' || (unsigned char)c < 32 ? '_' : c; while (!r.empty() && (r[0] == '.' || r[0] == ' ')) r.erase(0, 1); return r.empty() ? "game" : r.substr(0, 120); }

void place(const P &j, const std::string &from, const std::string &dir, const std::string &name) {
  std::string to = files::freeName(files::join(dir, plain(name)));
  if (!files::mkdirs(dir) || !files::move(from, to)) throw Stop{"move", to};
  change([&] { j->results.push_back(to); });
}

std::string setName(const std::string &first) { std::string n = files::name(first); for (int k = 0; k < 2; k++) { size_t d = n.rfind('.'); if (d == std::string::npos || d == 0 || (k && n.size() - d > 8)) break; n = n.substr(0, d); } return n; }

void run(const P &j) {
  std::string dir = work(*j);
  if (!files::mkdirs(dir)) throw Stop{"write", dir};
  for (size_t i = 0; i < j->sets.size(); i++) {
    Set &s = j->sets[i];
    std::string to = files::join(dir, std::to_string(i));
    if (s.done) continue;
    unpack(j, s.first, to);
    inside(j, to, 0);
    sync();
    // only now: everything of this set is out, checked and on the disk
    if (j->early && j->clean) erase(s.parts);
    change([&] { s.done = true; });
  }
  if (!j->read) {
    { std::lock_guard<std::mutex> g(lock); j->stage = "reading"; j->current.clear(); j->done = j->total = 0; }
    std::vector<Pkg> found;
    for (auto &p : j->pkgs) { Pkg r; if (!readPkg(p.path, r)) throw Stop{"bad_pkg", files::name(p.path)}; r.original = true; found.push_back(r); }
    for (size_t i = 0; i < j->sets.size(); i++) {
      std::string d = files::join(dir, std::to_string(i)), name = setName(j->sets[i].first);
      Found f;
      look(d, f, 0);
      for (auto &p : f.pkgs) { Pkg r; if (!readPkg(p, r)) throw Stop{"bad_pkg", files::name(p)}; found.push_back(r); }
      for (auto &g : f.games) place(j, g, j->dest, g == d || f.games.size() == 1 ? name : files::name(g));
      // neither packages nor a game: the owner still wants what was in there
      if (f.pkgs.empty() && f.games.empty() && files::isDir(d)) place(j, core(d), work(*j).compare(0, home.size(), home) ? files::parent(j->dest) + "/PayloadHub extracted" : home + "/extracted", name);
    }
    sortPkgs(found);
    // the same package may come in more than one file; a copy of ours that repeats another one is left out
    for (size_t i = 1; i < found.size();) {
      const Pkg &p = found[i - 1], &q = found[i];
      bool same = !q.id.empty() && p.id == q.id && p.kind == q.kind && p.version == q.version && p.size == q.size;
      if (same && !(p.original && q.original)) { size_t k = q.original ? i - 1 : i; unlink(found[k].path.c_str()); found.erase(found.begin() + (long)k); } else i++;
    }
    change([&] { j->pkgs = found; j->read = true; });
  }
  bool failed = false, unsure = false;
  if (!j->pkgs.empty()) {
    auto here = installer::find();
    std::string by = j->by;
    if (std::find(here.begin(), here.end(), by) == here.end()) { if (here.empty()) throw Stop{"no_installer", ""}; by = here[0]; }
    change([&] { j->by = by; j->stage = "installing"; });
    // these keep reading the package after they say that it ended
    if (!installer::sure(by)) unsure = true;
    std::string broken; // the game whose own package failed: its update and extras cannot go in
    for (size_t i = 0; i < j->pkgs.size(); i++) {
      Pkg p = j->pkgs[i];
      if (p.state == "handed") unsure = true;
      if (p.state == "done" || p.state == "handed") continue;
      stopIfAsked(j);
      if (!broken.empty() && p.titleId == broken) { change([&] { j->pkgs[i].state = "skipped"; }); failed = true; continue; }
      change([&] { j->current = p.title; });
      installer::install(by, p, [&] { std::lock_guard<std::mutex> g(lock); j->pkgs[i] = p; return !j->cancel; });
      if (p.state == "done" && !p.original && installer::sure(by)) unlink(p.path.c_str());
      if (p.state == "failed") { failed = true; if (p.kind == Pkg::GAME) broken = p.titleId; }
      if (p.state == "handed") unsure = true;
      change([&] { j->pkgs[i] = p; });
    }
  }
  if (!j->results.empty()) http(10101, "POST", "/api/v1/scan", "{\"reset_attempts\":false}", "application/json", 3); // Shadow Mount Plus, when it is there, shows the new game at once
  if (failed) throw Stop{"install", ""};
  if (unsure) { change([&] { j->kept = true; }); return; } // nobody is sure that it ended, so nothing may be deleted
  { std::lock_guard<std::mutex> g(lock); j->stage = "cleaning"; j->current.clear(); }
  sync();
  if (j->clean) {
    std::vector<std::string> gone;
    for (auto &s : j->sets) gone.insert(gone.end(), s.parts.begin(), s.parts.end());
    for (auto &p : j->pkgs) if (p.original) gone.push_back(p.path);
    erase(gone);
    // the folder that the phone made for this order; rmdir refuses it when something is still there
    for (auto &p : gone) if (p.find("/PayloadHub/inbox/") != std::string::npos) rmdir(files::parent(p).c_str());
  }
  files::removeAll(dir);
}

void *loop(void *) {
  while (true) {
    P j;
    { std::lock_guard<std::mutex> g(lock); for (auto &x : all) if (x->state == "queued") { j = x; j->state = "running"; j->error.clear(); j->arg.clear(); save(); break; } }
    if (!j) { usleep(300000); continue; }
    std::string state = "done", error, arg;
    try { run(j); }
    catch (Stop &s) { state = s.error == "canceled" ? "canceled" : "failed"; error = s.error; arg = s.arg; }
    catch (Locked &l) { state = "password"; arg = l.name; }
    catch (std::exception &e) { state = "failed"; error = "internal"; arg = e.what(); }
    change([&] { j->state = j->cancel && state != "done" ? "canceled" : state; j->error = error; j->arg = arg; j->stage.clear(); j->current.clear(); if (state == "done") j->passwords.clear(); });
    std::string say = j->notes[state == "done" && j->kept ? "kept" : state].text();
    if (state != "canceled") notify("Payload Hub\n" + (state == "password" ? arg : j->name) + "\n" + (say.empty() ? state : say));
  }
  return nullptr;
}

P find(const std::string &id) { for (auto &j : all) if (j->id == id) return j; return nullptr; }

/** Only places where the owner keeps files, never the system's own. */
bool allowed(const std::string &p) {
  if (p.find("/../") != std::string::npos || files::ends(p, "/..") || p.find("//") != std::string::npos) return false;
  std::vector<std::string> roots{"/data/", "/mnt/usb", "/mnt/ext"};
  if (const char *t = getenv("HUB_TEST_ROOT")) roots.push_back(t);
  for (auto &r : roots) if (p.size() > r.size() && !p.compare(0, r.size(), r)) return true;
  return false;
}

void passwordsOf(const Json &o, Job &j) { for (auto &p : o["passwords"].a) if (!p.text().empty()) j.passwords.push_back(p.text()); }
}

namespace jobs {
void start(const std::string &data) {
  home = data;
  files::mkdirs(home + "/work");
  std::string t; Json s;
  int64_t n = files::size(home + "/jobs.json");
  if (n > 0 && files::readAt(home + "/jobs.json", 0, (size_t)n, t) && Json::parse(t, s)) {
    counter = (long)s["counter"].n;
    for (auto &x : s["jobs"].a) {
      auto j = std::make_shared<Job>();
      j->id = x["id"].text(); j->name = x["name"].text(); j->dest = x["dest"].text(); j->by = x["installer"].text(); j->notes = x["notes"];
      j->clean = x["clean"].b; j->early = x["early"].b; j->read = x["read"].b; j->kept = x["kept"].b; j->state = x["state"].text(); j->error = x["error"].text(); j->arg = x["arg"].text();
      for (auto &y : x["sets"].a) { Set z; z.first = y["first"].text(); z.done = y["done"].b; for (auto &p : y["parts"].a) z.parts.push_back(p.text()); j->sets.push_back(z); }
      for (auto &y : x["pkgs"].a) {
        Pkg p; p.path = y["path"].text(); p.title = y["title"].text(); p.id = y["id"].text(); p.titleId = y["titleId"].text(); p.version = y["version"].text(); p.console = y["console"].text();
        p.kind = (Pkg::Kind)(int)y["kind"].n; p.size = (int64_t)y["size"].n; p.state = y["state"].text(); p.error = y["error"].text(); p.percent = (int)y["percent"].n; p.original = y["original"].b;
        // nobody watched how it ended, so it may well be installed
        if (p.state == "installing") { p.state = "failed"; p.error = "interrupted"; }
        j->pkgs.push_back(p);
      }
      for (auto &y : x["results"].a) j->results.push_back(y.text());
      if (j->state == "running" || j->state == "queued") { j->state = "failed"; j->error = "interrupted"; }
      if (!j->id.empty()) all.push_back(j);
    }
  }
  pthread_attr_t a; pthread_t th;
  pthread_attr_init(&a); pthread_attr_setstacksize(&a, 4 << 20); pthread_attr_setdetachstate(&a, PTHREAD_CREATE_DETACHED);
  pthread_create(&th, &a, loop, nullptr);
  pthread_attr_destroy(&a);
}
Json places() {
  Json a = Json::arr();
  a.a.push_back(Json::obj().set("path", "/data/homebrew").set("free", (long long)files::freeSpace(getenv("HUB_DATA") ? home : "/data")));
  for (const char *m : {"/mnt/ext0", "/mnt/ext1", "/mnt/usb0", "/mnt/usb1", "/mnt/usb2", "/mnt/usb3", "/mnt/usb4", "/mnt/usb5", "/mnt/usb6", "/mnt/usb7"})
    if (files::mounted(m)) a.a.push_back(Json::obj().set("path", std::string(m) + "/homebrew").set("free", (long long)files::freeSpace(m)));
  return a;
}
Json list() { std::lock_guard<std::mutex> g(lock); Json a = Json::arr(); for (auto &j : all) a.a.push_back(shown(*j)); return a; }
bool busy() { std::lock_guard<std::mutex> g(lock); for (auto &j : all) if (j->state == "running" || j->state == "queued") return true; return false; }

std::string add(const Json &o, std::string &id) {
  auto j = std::make_shared<Job>();
  j->name = o["name"].text(); j->dest = o["dest"].text().empty() ? "/data/homebrew" : o["dest"].text(); j->by = o["installer"].text(); j->notes = o["notes"];
  j->clean = o["clean"].b; j->early = o["early"].b;
  while (j->dest.size() > 1 && j->dest.back() == '/') j->dest.pop_back();
  if (!allowed(j->dest)) return "dest";
  passwordsOf(o, *j);
  std::vector<std::string> paths;
  for (auto &s : o["sets"].a) {
    Set z; z.first = s["first"].text();
    for (auto &p : s["parts"].a) z.parts.push_back(p.text());
    if (std::find(z.parts.begin(), z.parts.end(), z.first) == z.parts.end()) return "sets";
    paths.insert(paths.end(), z.parts.begin(), z.parts.end());
    j->sets.push_back(z);
  }
  for (auto &p : o["pkgs"].a) { Pkg k; k.path = p.text(); k.original = true; paths.push_back(k.path); j->pkgs.push_back(k); }
  if (paths.empty() || paths.size() > 5000) return "sets";
  for (auto &p : paths) { if (!allowed(p)) return "path"; if (files::size(p) < 0) return "missing:" + files::name(p); }
  if (j->name.empty()) j->name = files::name(paths[0]);
  std::lock_guard<std::mutex> g(lock);
  for (auto &x : all) if (x->state == "queued" || x->state == "running" || x->state == "password") for (auto &s : x->sets) for (auto &p : s.parts) if (std::find(paths.begin(), paths.end(), p) != paths.end()) return "already";
  j->id = id = std::to_string(++counter);
  all.push_back(j);
  save();
  return "";
}
std::string password(const std::string &id, const std::string &p) {
  std::lock_guard<std::mutex> g(lock);
  P j = find(id);
  if (!j || j->state != "password" || p.empty()) return "state";
  j->passwords.insert(j->passwords.begin(), p);
  j->state = "queued";
  save();
  return "";
}
std::string retry(const std::string &id, const Json &o) {
  std::lock_guard<std::mutex> g(lock);
  P j = find(id);
  if (!j || (j->state != "failed" && j->state != "canceled")) return "state";
  passwordsOf(o, *j);
  if (o["early"].b) j->early = true;
  if (!o["installer"].text().empty()) j->by = o["installer"].text();
  for (auto &p : j->pkgs) if (p.state == "failed" || p.state == "skipped") { p.state = "waiting"; p.error.clear(); p.percent = 0; }
  j->cancel = false;
  j->state = "queued";
  save();
  return "";
}
std::string cancel(const std::string &id) {
  std::lock_guard<std::mutex> g(lock);
  P j = find(id);
  if (!j || (j->state != "running" && j->state != "queued" && j->state != "password")) return "state";
  j->cancel = true;
  if (j->state != "running") { j->state = "canceled"; j->error = "canceled"; }
  save();
  return "";
}
std::string remove(const std::string &id) {
  std::string dir;
  {
    std::lock_guard<std::mutex> g(lock);
    P j = find(id);
    if (!j || j->state == "running" || j->state == "queued") return "state";
    dir = work(*j);
    all.erase(std::find(all.begin(), all.end(), j));
    save();
  }
  files::removeAll(dir);
  return "";
}
}
