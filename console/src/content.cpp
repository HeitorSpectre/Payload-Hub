#include "content.h"
#include "files.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#ifdef __SCE__
#include <dlfcn.h>
#endif

namespace {
const char *const DRIVES[] = {"", "/mnt/ext0", "/mnt/ext1"};
std::string root() { const char *r = getenv("HUB_ROOT"); return r ? r : ""; }

bool isTitle(const std::string &t) {
  if (t.size() != 9 || !t.compare(0, 4, "NPXS")) return false;
  for (size_t i = 0; i < 9; i++) if (i < 4 ? t[i] < 'A' || t[i] > 'Z' : t[i] < '0' || t[i] > '9') return false;
  return true;
}
bool isDir(const std::string &d) {
  if (d.empty() || d.size() > 16) return false;
  for (char c : d) if (!(c >= 'A' && c <= 'Z') && !(c >= '0' && c <= '9') && c != '_' && c != '-') return false;
  return true;
}
/** While a game is open the console keeps a folder for it here. */
bool running(const std::string &title) {
  for (auto &i : files::list(root() + "/mnt/sandbox")) if (!i.name.compare(0, 9, title)) return true;
  return false;
}
int uninstall(const std::string &title, bool patch, const std::string &dir, const std::string &path) {
#ifdef __SCE__
  (void)path;
  // opened only when it is needed: linked in, a console that refuses it would not start this program at all
  static int (*start)() = nullptr, (*pat)(const char *) = nullptr, (*addcont)(const char *, const char *) = nullptr;
  static bool ready = false;
  if (!ready) {
    static void *lib = nullptr;
    if (!lib && !(lib = dlopen("libSceAppInstUtil.sprx", RTLD_LAZY))) return -1;
    start = (int (*)())dlsym(lib, "sceAppInstUtilInitialize");
    pat = (int (*)(const char *))dlsym(lib, "sceAppInstUtilAppUnInstallPat");
    addcont = (int (*)(const char *, const char *))dlsym(lib, "sceAppInstUtilAppUnInstallAddcont");
    if (!start || !pat || !addcont) return -1;
    if (int e = start()) return e;
    ready = true;
  }
  // the system reads all 32 bytes of the folder name
  char d[32]; memset(d, 0, sizeof d); memcpy(d, dir.data(), dir.size());
  return patch ? pat(title.c_str()) : addcont(title.c_str(), d);
#else
  (void)title; (void)patch; (void)dir;
  if (const char *e = getenv("HUB_UNINSTALL_ERROR")) return (int)strtoul(e, nullptr, 0);
  return files::removeAll(path) ? 0 : -1;
#endif
}
}

std::string content::remove(const std::string &title, const std::string &kind, const std::string &dir) {
  static std::mutex one;
  std::lock_guard<std::mutex> l(one);
  bool patch = kind == "patch";
  if (!isTitle(title) || (!patch && (kind != "dlc" || !isDir(dir)))) return "invalid";
  std::string path;
  for (auto d : DRIVES) {
    std::string p = root() + d + (patch ? "/user/patch/" : "/user/addcont/") + title + (patch ? "" : "/" + dir);
    if (files::isDir(p)) { path = p; break; }
  }
  if (path.empty()) return "missing";
  if (running(title)) return "running";
  int e = uninstall(title, patch, dir, path);
  if (!e) return "";
  char t[16]; snprintf(t, sizeof t, "0x%08X", (unsigned)e);
  return t;
}
