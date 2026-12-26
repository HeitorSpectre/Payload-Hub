#pragma once
#include <map>
#include <string>
#include <vector>

/** Just enough JSON for the phone and the installers. Reading a missing key gives an empty value. */
struct Json {
  enum Type { NUL, BOOL, NUM, STR, ARR, OBJ } type = NUL;
  bool b = false;
  double n = 0;
  std::string s;
  std::vector<Json> a;
  std::map<std::string, Json> o;

  Json() {}
  Json(bool v) : type(BOOL), b(v) {}
  Json(int v) : type(NUM), n(v) {}
  Json(long v) : type(NUM), n((double)v) {}
  Json(long long v) : type(NUM), n((double)v) {}
  Json(unsigned long v) : type(NUM), n((double)v) {}
  Json(unsigned long long v) : type(NUM), n((double)v) {}
  Json(const char *v) : type(STR), s(v) {}
  Json(const std::string &v) : type(STR), s(v) {}
  static Json arr() { Json j; j.type = ARR; return j; }
  static Json obj() { Json j; j.type = OBJ; return j; }

  const Json &operator[](const std::string &k) const { static const Json none; auto i = o.find(k); return i == o.end() ? none : i->second; }
  Json &set(const std::string &k, const Json &v) { type = OBJ; o[k] = v; return *this; }
  /** Text of a string, a number or a truth value. */
  std::string text() const;
  std::string dump() const;
  static bool parse(const std::string &in, Json &out);
};
