#include "pkg.h"
#include "files.h"
#include "json.h"
#include <algorithm>
#include <cstring>
#include <map>

namespace {
uint32_t be(const std::string &b, size_t o) { return o + 4 > b.size() ? 0 : (uint32_t)(uint8_t)b[o] << 24 | (uint32_t)(uint8_t)b[o + 1] << 16 | (uint32_t)(uint8_t)b[o + 2] << 8 | (uint8_t)b[o + 3]; }
uint32_t le(const std::string &b, size_t o, size_t n) { uint32_t v = 0; if (o + n > b.size()) return 0; for (size_t i = n; i--;) v = v << 8 | (uint8_t)b[o + i]; return v; }

std::map<std::string, std::string> sfo(const std::string &b) {
  std::map<std::string, std::string> r;
  if (b.size() < 20 || le(b, 0, 4) != 0x46535000) return r;
  size_t keys = le(b, 8, 4), data = le(b, 12, 4), n = le(b, 16, 4);
  for (size_t i = 0; i < n && i < 256; i++) {
    size_t e = 20 + i * 16, k = keys + le(b, e, 2), v = data + le(b, e + 12, 4), len = le(b, e + 4, 4);
    if (e + 16 > b.size() || k >= b.size() || v >= b.size() || le(b, e + 2, 2) == 0x0404) continue;
    r[std::string(b.c_str() + k)] = std::string(b.substr(v, len).c_str());
  }
  return r;
}
bool has(const std::string &s, const char *w) { return s.find(w) != std::string::npos; }
}

bool readPkg(const std::string &path, Pkg &p) {
  int64_t size = files::size(path);
  std::string h;
  if (size < 0x100 || !files::readAt(path, 0, 0x100, h)) return false;
  uint32_t magic = be(h, 0);
  uint64_t base = 0;
  if (magic == 0x7F464948) base = (uint64_t)le(h, 0x58, 4) | (uint64_t)le(h, 0x5C, 4) << 32;
  else if (magic == 0x7F4C4948) base = (uint64_t)le(h, 0x30, 4) | (uint64_t)le(h, 0x34, 4) << 32;
  else if (magic != 0x7F434E54) return false;
  p.path = path;
  p.size = size;
  p.console = base ? "PS5" : "PS4";
  p.title = files::name(path);
  bool known = false;
  std::string params, table;
  if (base < (uint64_t)size && files::readAt(path, base, 0x100, h) && be(h, 0) == 0x7F434E54) {
    std::string id = std::string(h.substr(0x40, 36).c_str());
    if (id.size() == 36 && id[6] == '-' && id[16] == '_') { p.id = id; p.titleId = id.substr(7, 9); }
    uint32_t type = be(h, 0x74), n = be(h, 0x10);
    if (type == 0x1E || type == 0x41000000) { p.kind = Pkg::PATCH; known = true; }
    if (n > 0 && n <= 4096 && files::readAt(path, base + be(h, 0x18), n * 32, table)) for (uint32_t i = 0; i < n; i++) {
      uint32_t key = be(table, i * 32), at = be(table, i * 32 + 16), len = be(table, i * 32 + 20);
      if ((key != 0x1000 && key != 0x2000) || len == 0 || len > 4000000 || !files::readAt(path, base + at, len, params)) continue;
      if (key == 0x1000) {
        auto m = sfo(params);
        std::string c = m["CATEGORY"];
        if (!m["TITLE"].empty()) p.title = m["TITLE"];
        p.version = m["APP_VER"].empty() ? m["VERSION"] : m["APP_VER"];
        if (!c.compare(0, 2, "gp")) { p.kind = Pkg::PATCH; known = true; }
        else if (!c.compare(0, 2, "ac") || !c.compare(0, 2, "al")) { p.kind = Pkg::EXTRA; known = true; }
        else if (!c.compare(0, 2, "gd")) { p.kind = Pkg::GAME; known = true; }
      } else {
        Json j;
        if (params.compare(0, 3, "\xEF\xBB\xBF") == 0) params.erase(0, 3);
        while (!params.empty() && !params.back()) params.pop_back();
        if (!Json::parse(params, j)) continue;
        const Json &l = j["localizedParameters"];
        std::string t = l[l["defaultLanguage"].text()]["titleName"].text();
        if (!t.empty()) p.title = t;
        p.version = j["contentVersion"].text();
      }
    }
  }
  // some packages do not say what they are, and then only their name is left
  if (!known) {
    std::string n = files::lower(files::name(path));
    if (has(n, "dlc") || has(n, "addon") || has(n, "add-on")) p.kind = Pkg::EXTRA;
    else if (has(n, "update") || has(n, "patch") || has(n, "backport")) p.kind = Pkg::PATCH;
  }
  return true;
}

int compareVersions(const std::string &a, const std::string &b) {
  size_t i = 0, j = 0;
  auto next = [](const std::string &s, size_t &k) { while (k < s.size() && !isdigit((unsigned char)s[k])) k++; long v = 0; while (k < s.size() && isdigit((unsigned char)s[k])) v = v * 10 + (s[k++] - '0'); return v; };
  while (i < a.size() || j < b.size()) { long x = next(a, i), y = next(b, j); if (x != y) return x < y ? -1 : 1; }
  return 0;
}

void sortPkgs(std::vector<Pkg> &l) {
  std::stable_sort(l.begin(), l.end(), [](const Pkg &a, const Pkg &b) {
    if (a.titleId != b.titleId) return a.titleId < b.titleId;
    if (a.kind != b.kind) return a.kind < b.kind;
    int v = compareVersions(a.version, b.version);
    if (v) return v < 0;
    return a.path < b.path;
  });
}
