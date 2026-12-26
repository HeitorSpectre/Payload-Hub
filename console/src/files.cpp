#include "files.h"
#include <cerrno>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>
#ifdef __SCE__
#include <sys/mount.h>
#include <sys/param.h>
#endif

namespace files {
std::vector<Item> list(const std::string &dir) {
  std::vector<Item> r;
  DIR *d = opendir(dir.c_str());
  if (!d) return r;
  while (dirent *e = readdir(d)) {
    std::string n = e->d_name;
    struct stat st;
    if (n == "." || n == ".." || lstat(join(dir, n).c_str(), &st)) continue;
    r.push_back({n, S_ISDIR(st.st_mode), S_ISLNK(st.st_mode), (int64_t)st.st_size});
  }
  closedir(d);
  return r;
}
int64_t size(const std::string &p) { struct stat st; return stat(p.c_str(), &st) || !S_ISREG(st.st_mode) ? -1 : (int64_t)st.st_size; }
bool isDir(const std::string &p) { struct stat st; return !stat(p.c_str(), &st) && S_ISDIR(st.st_mode); }
bool exists(const std::string &p) { struct stat st; return !lstat(p.c_str(), &st); }
bool mkdirs(const std::string &p) {
  if (p.empty() || p == "/" || isDir(p)) return true;
  if (!mkdirs(parent(p))) return false;
  if (mkdir(p.c_str(), 0777) && errno != EEXIST) return false;
  chmod(p.c_str(), 0777);
  return isDir(p);
}
bool removeAll(const std::string &p) {
  struct stat st;
  if (lstat(p.c_str(), &st)) return errno == ENOENT;
  if (!S_ISDIR(st.st_mode)) return !unlink(p.c_str());
  bool ok = true;
  for (auto &i : list(p)) ok = removeAll(join(p, i.name)) && ok;
  return !rmdir(p.c_str()) && ok;
}
int64_t freeSpace(const std::string &p) {
#ifdef __SCE__
  struct statfs s;
  if (statfs(p.c_str(), &s)) return -1;
  return (int64_t)s.f_bavail * (int64_t)s.f_bsize;
#else
  struct statvfs s;
  if (statvfs(p.c_str(), &s)) return -1;
  return (int64_t)s.f_bavail * (int64_t)s.f_frsize;
#endif
}
bool mounted(const std::string &p) {
  struct stat a, b;
  return !stat(p.c_str(), &a) && !stat(parent(p).c_str(), &b) && S_ISDIR(a.st_mode) && a.st_dev != b.st_dev;
}
static bool copy(const std::string &from, const std::string &to) {
  if (isDir(from)) { if (!mkdirs(to)) return false; for (auto &i : list(from)) if (!i.link && !copy(join(from, i.name), join(to, i.name))) return false; return true; }
  int a = open(from.c_str(), O_RDONLY), b = open(to.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0666);
  std::vector<char> buf(1 << 20);
  bool ok = a >= 0 && b >= 0;
  while (ok) {
    ssize_t n = read(a, buf.data(), buf.size());
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) { ok = n == 0; break; }
    for (ssize_t d = 0; ok && d < n;) { ssize_t w = write(b, buf.data() + d, (size_t)(n - d)); if (w < 0 && errno == EINTR) continue; if (w <= 0) ok = false; else d += w; }
  }
  ok = ok && !fsync(b);
  if (a >= 0) close(a);
  if (b >= 0) ok = !close(b) && ok;
  return ok;
}
bool move(const std::string &from, const std::string &to) {
  if (!rename(from.c_str(), to.c_str())) return true;
  if (errno != EXDEV) return false;
  if (copy(from, to)) { removeAll(from); return true; }
  removeAll(to);
  return false;
}
std::string name(const std::string &p) { auto i = p.rfind('/'); return i == std::string::npos ? p : p.substr(i + 1); }
std::string parent(const std::string &p) { auto i = p.rfind('/'); return i == std::string::npos || i == 0 ? "/" : p.substr(0, i); }
std::string join(const std::string &a, const std::string &b) { return a.empty() || a.back() == '/' ? a + b : a + "/" + b; }
std::string freeName(const std::string &p) { std::string r = p; for (int i = 2; exists(r); i++) r = p + " (" + std::to_string(i) + ")"; return r; }
std::string lower(std::string s) { for (auto &c : s) if (c >= 'A' && c <= 'Z') c = (char)(c + 32); return s; }
bool ends(const std::string &s, const char *x) { size_t n = strlen(x); return s.size() >= n && lower(s.substr(s.size() - n)) == x; }
bool readAt(const std::string &p, uint64_t at, size_t n, std::string &out) {
  int fd = open(p.c_str(), O_RDONLY);
  if (fd < 0) return false;
  out.resize(n);
  size_t got = 0;
  while (got < n) { ssize_t r = pread(fd, &out[got], n - got, (off_t)(at + got)); if (r < 0 && errno == EINTR) continue; if (r <= 0) break; got += (size_t)r; }
  close(fd);
  out.resize(got);
  return got == n;
}
bool save(const std::string &p, const std::string &data) {
  std::string t = p + ".tmp";
  int fd = open(t.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0666);
  if (fd < 0) return false;
  size_t done = 0;
  while (done < data.size()) { ssize_t r = write(fd, data.data() + done, data.size() - done); if (r < 0 && errno == EINTR) continue; if (r <= 0) break; done += (size_t)r; }
  bool ok = done == data.size() && !fsync(fd);
  ok = !close(fd) && ok;
  if (ok && !rename(t.c_str(), p.c_str())) return true;
  unlink(t.c_str());
  return false;
}
}
