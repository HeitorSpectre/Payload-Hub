#include "json.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace {
void quote(const std::string &s, std::string &out) {
  out += '"';
  for (unsigned char c : s) {
    if (c == '"' || c == '\\') { out += '\\'; out += (char)c; }
    else if (c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); out += b; }
    else out += (char)c;
  }
  out += '"';
}

void write(const Json &j, std::string &out) {
  switch (j.type) {
    case Json::NUL: out += "null"; break;
    case Json::BOOL: out += j.b ? "true" : "false"; break;
    case Json::NUM: { char b[40]; if (std::floor(j.n) == j.n && std::fabs(j.n) < 9e15) snprintf(b, sizeof b, "%lld", (long long)j.n); else snprintf(b, sizeof b, "%.6g", j.n); out += b; break; }
    case Json::STR: quote(j.s, out); break;
    case Json::ARR: { out += '['; bool f = true; for (auto &x : j.a) { if (!f) out += ','; f = false; write(x, out); } out += ']'; break; }
    case Json::OBJ: { out += '{'; bool f = true; for (auto &x : j.o) { if (!f) out += ','; f = false; quote(x.first, out); out += ':'; write(x.second, out); } out += '}'; break; }
  }
}

struct Reader {
  const char *p, *e;
  void ws() { while (p < e && (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r')) p++; }
  bool word(const char *w) { size_t n = strlen(w); if ((size_t)(e - p) < n || memcmp(p, w, n)) return false; p += n; return true; }
  bool hex(unsigned &v) { if (e - p < 4) return false; v = 0; for (int i = 0; i < 4; i++) { char c = *p++; int d = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1; if (d < 0) return false; v = v * 16 + (unsigned)d; } return true; }
  static void utf8(unsigned c, std::string &o) {
    if (c < 0x80) o += (char)c;
    else if (c < 0x800) { o += (char)(0xC0 | c >> 6); o += (char)(0x80 | (c & 63)); }
    else if (c < 0x10000) { o += (char)(0xE0 | c >> 12); o += (char)(0x80 | (c >> 6 & 63)); o += (char)(0x80 | (c & 63)); }
    else { o += (char)(0xF0 | c >> 18); o += (char)(0x80 | (c >> 12 & 63)); o += (char)(0x80 | (c >> 6 & 63)); o += (char)(0x80 | (c & 63)); }
  }
  bool str(std::string &o) {
    if (p >= e || *p != '"') return false;
    p++;
    while (p < e && *p != '"') {
      if (*p != '\\') { o += *p++; continue; }
      if (++p >= e) return false;
      char c = *p++;
      switch (c) {
        case 'n': o += '\n'; break; case 't': o += '\t'; break; case 'r': o += '\r'; break; case 'b': o += '\b'; break; case 'f': o += '\f'; break;
        case 'u': {
          unsigned v, w;
          if (!hex(v)) return false;
          if (v >= 0xD800 && v < 0xDC00 && e - p >= 6 && p[0] == '\\' && p[1] == 'u') { p += 2; if (!hex(w)) return false; v = 0x10000 + ((v - 0xD800) << 10) + (w - 0xDC00); }
          utf8(v, o); break;
        }
        default: o += c;
      }
    }
    if (p >= e) return false;
    p++;
    return true;
  }
  bool value(Json &j, int depth) {
    ws();
    if (p >= e || depth > 40) return false;
    if (*p == '"') { j.type = Json::STR; return str(j.s); }
    if (*p == '{') {
      j.type = Json::OBJ; p++; ws();
      if (p < e && *p == '}') { p++; return true; }
      while (true) {
        std::string k; ws();
        if (!str(k)) return false;
        ws(); if (p >= e || *p++ != ':') return false;
        if (!value(j.o[k], depth + 1)) return false;
        ws(); if (p >= e) return false;
        char c = *p++; if (c == '}') return true; if (c != ',') return false;
      }
    }
    if (*p == '[') {
      j.type = Json::ARR; p++; ws();
      if (p < e && *p == ']') { p++; return true; }
      while (true) {
        j.a.emplace_back();
        if (!value(j.a.back(), depth + 1)) return false;
        ws(); if (p >= e) return false;
        char c = *p++; if (c == ']') return true; if (c != ',') return false;
      }
    }
    if (word("true")) { j = Json(true); return true; }
    if (word("false")) { j = Json(false); return true; }
    if (word("null")) { j = Json(); return true; }
    std::string t;
    while (p < e && (strchr("+-.eE", *p) || (*p >= '0' && *p <= '9')) && *p) t += *p++;
    if (t.empty()) return false;
    j.type = Json::NUM; j.n = strtod(t.c_str(), nullptr);
    return true;
  }
};
}

std::string Json::text() const { return type == STR ? s : type == NUM || type == BOOL ? dump() : ""; }
std::string Json::dump() const { std::string r; write(*this, r); return r; }
bool Json::parse(const std::string &in, Json &out) { Reader r{in.data(), in.data() + in.size()}; out = Json(); if (!r.value(out, 0)) return false; r.ws(); return r.p == r.e; }
