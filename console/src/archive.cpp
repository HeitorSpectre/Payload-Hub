// 7-Zip's own headers go first: they define the types the rest needs
#include "../../../../Common/MyWindows.h"
#include "../../../../Common/MyInitGuid.h"
#include "../../../../Common/MyCom.h"
#include "../../../../Common/StringConvert.h"
#include "../../../../Common/UTFConvert.h"
#include "../../../../Windows/PropVariant.h"
#include "../../../Common/StreamUtils.h"
#include "../../../UI/Common/LoadCodecs.h"
#include "../../../UI/Common/OpenArchive.h"
#include "../../../IPassword.h"

#include "archive.h"
#include "files.h"
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <regex>
#include <sys/stat.h>
#include <unistd.h>

using namespace NWindows;
using namespace NArchive::NExtract;

/** The engine asks this about the names of the next parts: they must be in the same folder. */
bool IsSafePath(const UString &path);
bool IsSafePath(const UString &path) { return !path.IsEmpty() && path.Find(L'/') < 0 && path.Find(L'\\') < 0 && path != L".."; }

namespace archive {
namespace {
const uint64_t TRY_LIMIT = 64ull << 20;

UString wide(const std::string &s) { return GetUnicodeString(AString(s.c_str()), CP_UTF8); }
std::string narrow(const UString &s) { AString a; ConvertUnicodeToUTF8(s, a); return std::string(a.Ptr(), a.Len()); }

HRESULT give(const std::string &password, bool &asked, BSTR *out) {
  asked = true;
  if (password.empty()) return E_ABORT;
  return StringToBstr(wide(password), out);
}

struct Asker Z7_final : public IOpenCallbackUI {
  const std::string &password;
  std::function<bool()> alive;
  bool asked = false;
  Asker(const std::string &p, std::function<bool()> a) : password(p), alive(a) {}
  virtual ~Asker() {}
  HRESULT go() { return !alive || alive() ? S_OK : E_ABORT; }
  HRESULT Open_CheckBreak() override { return go(); }
  HRESULT Open_SetTotal(const UInt64 *, const UInt64 *) override { return go(); }
  HRESULT Open_SetCompleted(const UInt64 *, const UInt64 *) override { return go(); }
  HRESULT Open_Finished() override { return S_OK; }
  HRESULT Open_CryptoGetTextPassword(BSTR *p) override { return give(password, asked, p); }
};

/** Keeps what one file needs while it is being written, or while it is only being tried. */
struct Out {
  int fd = -1;
  int error = 0;
  uint64_t size = 0;
  uint64_t limit = 0; // only when trying
  bool full = false;
  std::string head;
};

Z7_CLASS_IMP_COM_1(Sink, ISequentialOutStream)
public:
  Out *out = nullptr;
  std::function<bool(uint64_t)> wrote;
};
Z7_COM7F_IMF(Sink::Write(const void *data, UInt32 size, UInt32 *processed)) {
  if (processed) *processed = 0;
  if (out->head.size() < 4) out->head.append((const char *)data, size < 4 ? size : 4);
  const char *p = (const char *)data;
  UInt32 left = out->fd < 0 ? 0 : size;
  while (left) {
    ssize_t n = write(out->fd, p, left);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) { out->error = n < 0 ? errno : ENOSPC; return E_FAIL; }
    p += n; left -= (UInt32)n;
  }
  out->size += size;
  if (processed) *processed = size;
  if (out->limit && out->size >= out->limit) { out->full = true; return E_ABORT; }
  return !wrote || wrote(size) ? S_OK : E_ABORT;
}

struct Entry { std::string path; bool dir = false; bool link = false; bool locked = false; bool sized = false; uint64_t size = 0; };

bool flag(IInArchive *a, UInt32 i, PROPID id) { NCOM::CPropVariant v; return a->GetProperty(i, id, &v) == S_OK && v.vt == VT_BOOL && v.boolVal != VARIANT_FALSE; }

/** The path inside the archive, made safe: it can never leave the folder it is extracted to. */
std::string clean(const std::string &in) {
  std::string r, part;
  auto add = [&] {
    if (part.size() == 2 && part[1] == ':') part.clear();
    if (!part.empty() && part != "." && part != "..") r = r.empty() ? part : r + "/" + part;
    part.clear();
  };
  for (char c : in) { if (c == '/' || c == '\\') add(); else if ((unsigned char)c >= 32) part += c; }
  add();
  return r;
}

Z7_CLASS_IMP_COM_2(Taker, IArchiveExtractCallback, ICryptoGetTextPassword)
  Z7_IFACE_COM7_IMP(IProgress)
public:
  const std::vector<Entry> *items = nullptr;
  std::string dir, password;
  Progress progress;
  bool trying = false, proven = false;
  uint64_t total = 0, done = 0, decoded = 0;
  Out out;
  int current = -1;
  bool asked = false, stopped = false;
  Result result = OK;
private:
  void close_() { if (out.fd >= 0) { if (::close(out.fd) && !out.error) out.error = errno; out.fd = -1; } }
};
Z7_COM7F_IMF(Taker::SetTotal(UInt64)) { return S_OK; }
Z7_COM7F_IMF(Taker::SetCompleted(const UInt64 *n)) {
  if (n) decoded = *n;
  // a solid set may need much reading before the file we want
  if (trying && decoded > TRY_LIMIT) { out.full = true; return E_ABORT; }
  if (progress && !progress(done, total, "")) { stopped = true; return E_ABORT; }
  return S_OK;
}
Z7_COM7F_IMF(Taker::GetStream(UInt32 index, ISequentialOutStream **stream, Int32 mode)) {
  *stream = nullptr;
  close_();
  current = -1;
  if (mode != NAskMode::kExtract) return S_OK;
  const Entry &e = (*items)[index];
  if (!trying) {
    std::string path = files::join(dir, e.path);
    if (e.link || e.path.empty()) return S_OK; // links could point anywhere, and no game needs them
    if (e.dir) { if (!files::mkdirs(path)) { result = errno == ENOSPC ? SPACE : WRITE_ERROR; return E_FAIL; } return S_OK; }
    if (!files::mkdirs(files::parent(path))) { result = errno == ENOSPC ? SPACE : WRITE_ERROR; return E_FAIL; }
    out = Out();
    out.fd = ::open(path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0666);
    if (out.fd < 0) { result = errno == ENOSPC ? SPACE : WRITE_ERROR; return E_FAIL; }
    if (progress && !progress(done, total, e.path)) { stopped = true; return E_ABORT; }
  } else { out = Out(); out.limit = TRY_LIMIT; }
  current = (int)index;
  Sink *s = new Sink;
  CMyComPtr<ISequentialOutStream> keep = s;
  s->out = &out;
  s->wrote = [this](uint64_t n) { done += n; if (!progress || progress(done, total, "")) return true; stopped = true; return false; };
  *stream = keep.Detach();
  return S_OK;
}
Z7_COM7F_IMF(Taker::PrepareOperation(Int32)) { return S_OK; }
Z7_COM7F_IMF(Taker::SetOperationResult(Int32 r)) {
  close_();
  int i = current;
  current = -1;
  if (out.error) { result = out.error == ENOSPC || out.error == EDQUOT ? SPACE : WRITE_ERROR; return E_FAIL; }
  if (r == NOperationResult::kOK) {
    const Entry *e = i >= 0 ? &(*items)[(size_t)i] : nullptr;
    if (e && e->sized && out.size != e->size) { result = DAMAGED; return E_FAIL; }
    return S_OK;
  }
  bool locked = asked || (i >= 0 && (*items)[(size_t)i].locked);
  switch (r) {
    case NOperationResult::kWrongPassword: result = password.empty() ? PASSWORD : WRONG; break;
    case NOperationResult::kUnsupportedMethod: result = UNSUPPORTED; break;
    case NOperationResult::kUnavailable: case NOperationResult::kUnexpectedEnd: result = MISSING_PART; break;
    default: result = locked && !proven ? (password.empty() ? PASSWORD : WRONG) : DAMAGED;
  }
  return E_FAIL; // one bad file is enough: nothing of this set may be installed
}
Z7_COM7F_IMF(Taker::CryptoGetTextPassword(BSTR *p)) { return give(password, asked, p); }

CCodecs *codecs() {
  static CMyComPtr<IUnknown> keep;
  static CCodecs *c = [] { CCodecs *n = new CCodecs; keep = n; n->Load(); return n; }();
  return c;
}

struct Opened {
  CObjectVector<COpenType> types;
  CIntVector excluded;
  CArchiveLink link;
  std::vector<Entry> items;

  Result open(const std::string &path, const std::string &password, const std::function<bool()> &alive, Info &info) {
    if (files::size(path) < 0) return MISSING_PART;
    Asker ask(password, alive);
    COpenOptions o;
    CObjectVector<CProperty> none;
    o.props = &none; // the engine leaves this one unset
    o.codecs = codecs();
    o.types = &types;
    o.excludedFormats = &excluded;
    o.filePath = wide(path);
    HRESULT h = link.Open_Strict(o, &ask);
    if (h == E_OUTOFMEMORY) return MEMORY;
    if (h != S_OK) {
      if (alive && !alive()) return CANCELED;
      if (ask.asked) return password.empty() ? PASSWORD : WRONG;
      UInt32 f = link.NonOpen_ErrorInfo.GetErrorFlags();
      if (f & (kpv_ErrorFlags_UnexpectedEnd | kpv_ErrorFlags_UnavailableStart)) return MISSING_PART;
      return files::size(path) > 0 && link.NonOpen_ErrorInfo.ErrorFormatIndex >= 0 ? DAMAGED : NOT_ARCHIVE;
    }
    const CArc &arc = *link.GetArc();
    for (unsigned k = 0; k < link.Arcs.Size(); k++) {
      UInt32 f = link.Arcs[k].ErrorInfo.GetErrorFlags();
      if (f & (kpv_ErrorFlags_UnexpectedEnd | kpv_ErrorFlags_UnavailableStart)) return MISSING_PART;
      if (f & kpv_ErrorFlags_HeadersError) return DAMAGED;
    }
    // a gap in the parts looks like a wrong password later on, so it is found first
    for (unsigned k = 0; k < link.Arcs.Size(); k++) {
      NCOM::CPropVariant e;
      if (link.Arcs[k].Archive->GetArchiveProperty(kpidError, &e) != S_OK || e.vt != VT_BSTR) continue;
      std::string text = narrow(e.bstrVal), lead = "Missing volume : ";
      size_t at = text.find(lead);
      if (at == std::string::npos) continue;
      text = text.substr(at + lead.size());
      info = Info(); info.missing = files::name(text.substr(0, text.find('\n')));
      return MISSING_PART;
    }
    UInt32 n = 0;
    if (arc.Archive->GetNumberOfItems(&n) != S_OK) return DAMAGED;
    info = Info();
    info.proven = ask.asked && !password.empty(); // the list of files is locked too, and it opened
    items.resize(n);
    for (UInt32 i = 0; i < n; i++) {
      Entry &e = items[i];
      UString p;
      if (arc.GetItem_Path(i, p) != S_OK) return DAMAGED;
      e.path = clean(narrow(p));
      bool dir = false;
      Archive_IsItem_Dir(arc.Archive, i, dir);
      e.dir = dir;
      NCOM::CPropVariant l;
      e.link = arc.Archive->GetProperty(i, kpidSymLink, &l) == S_OK && l.vt == VT_BSTR && l.bstrVal && l.bstrVal[0];
      if (!e.link) { NCOM::CPropVariant a; if (arc.Archive->GetProperty(i, kpidPosixAttrib, &a) == S_OK && a.vt == VT_UI4) e.link = (a.ulVal & 0170000) == 0120000; }
      e.locked = !dir && flag(arc.Archive, i, kpidEncrypted);
      UInt64 size = 0;
      bool sized = false;
      if (!dir) arc.GetItem_Size(i, size, sized);
      e.size = size; e.sized = sized;
      if (dir) continue;
      if (e.locked) info.locked = true;
      if (!sized) info.sizeKnown = false;
      info.unpacked += size;
      if (size > info.largest) info.largest = size;
    }
    return OK;
  }

  Result take(Taker *t, const UInt32 *which, UInt32 count) {
    CMyComPtr<IArchiveExtractCallback> keep = t;
    t->items = &items;
    HRESULT h = link.GetArchive()->Extract(which, count, 0, keep);
    if (t->result != OK) return t->result;
    if (t->stopped) return CANCELED;
    if (t->out.error) return t->out.error == ENOSPC || t->out.error == EDQUOT ? SPACE : WRITE_ERROR;
    if (h == S_OK || t->out.full) return OK;
    if (h == E_OUTOFMEMORY) return MEMORY;
    if (t->asked && t->password.empty()) return PASSWORD;
    return t->asked && !t->proven ? WRONG : DAMAGED;
  }
};

bool packageHead(const std::string &h) { return h.size() >= 4 && h[0] == 0x7F && (!memcmp(&h[1], "CNT", 3) || !memcmp(&h[1], "FIH", 3) || !memcmp(&h[1], "LIH", 3)); }

const std::regex SINGLE("(.+)\\.(7z|zipx?|rar|tar|tgz|tbz2?|txz|tzst|gz|bz2|xz|zst|lzma|lzh|lha|arj|cab|cpio|xar)", std::regex::icase);
const std::regex PART_RAR("(.+)\\.part(\\d+)\\.rar", std::regex::icase);
const std::regex NUMBERED("(.+)\\.(\\d{3,4})");
}

const char *code(Result r) {
  switch (r) {
    case OK: return "ok"; case PASSWORD: return "password"; case WRONG: return "wrong_password"; case MISSING_PART: return "missing_part"; case DAMAGED: return "damaged";
    case UNSUPPORTED: return "unsupported"; case NOT_ARCHIVE: return "not_archive"; case SPACE: return "space"; case WRITE_ERROR: return "write"; case MEMORY: return "memory"; default: return "canceled";
  }
}

Result check(const std::string &first, const std::string &password, Info &info, const std::function<bool()> &alive) {
  try {
    Opened a;
    Result r = a.open(first, password, alive, info);
    if (r != OK || !info.locked) return r;
    if (password.empty()) return PASSWORD;
    // the smallest locked file is the quickest one to check to the end
    int best = -1;
    for (size_t i = 0; i < a.items.size(); i++) { auto &e = a.items[i]; if (e.locked && !e.dir && e.size && (best < 0 || e.size < a.items[(size_t)best].size)) best = (int)i; }
    if (best < 0) return OK;
    Taker *t = new Taker;
    CMyComPtr<IArchiveExtractCallback> keep = t;
    t->password = password;
    t->trying = true; t->proven = info.proven;
    t->progress = [&](uint64_t, uint64_t, const std::string &) { return !alive || alive(); };
    UInt32 n = (UInt32)best;
    r = a.take(t, &n, 1);
    // stored files give no error until their very end, but a package always starts the same way
    if (r == OK && t->out.full && !t->out.head.empty() && files::ends(a.items[(size_t)best].path, ".pkg") && !packageHead(t->out.head)) return WRONG;
    if (r == OK && !t->out.full) info.proven = true;
    return r;
  } catch (std::bad_alloc &) { return MEMORY; } catch (...) { return DAMAGED; }
}

Result extract(const std::string &first, const std::string &password, const std::string &dir, bool proven, const Progress &progress) {
  try {
    Opened a;
    Info info;
    Result r = a.open(first, password, [&] { return !progress || progress(0, 0, ""); }, info);
    if (r != OK) return r;
    Taker *t = new Taker;
    CMyComPtr<IArchiveExtractCallback> keep = t;
    t->password = password; t->proven = proven; t->dir = dir; t->progress = progress; t->total = info.sizeKnown ? info.unpacked : 0;
    if (!files::mkdirs(dir)) return errno == ENOSPC ? SPACE : WRITE_ERROR;
    return a.take(t, nullptr, (UInt32)(Int32)-1);
  } catch (std::bad_alloc &) { return MEMORY; } catch (...) { return DAMAGED; }
}

bool opens(const std::string &n) {
  std::smatch m;
  if (std::regex_match(n, m, PART_RAR)) return std::stoul(m[2].str().substr(0, 6)) == 1;
  if (std::regex_match(n, m, NUMBERED)) return std::stoul(m[2].str()) == 1;
  return std::regex_match(n, m, SINGLE);
}

std::vector<std::string> parts(const std::string &first) {
  std::string dir = files::parent(first), n = files::name(first);
  std::vector<std::string> r{first};
  std::smatch m;
  auto matching = [&](const std::string &base, const std::regex &rest) {
    for (auto &i : files::list(dir)) if (!i.dir && i.name != n && i.name.size() > base.size() && files::lower(i.name.substr(0, base.size())) == files::lower(base) && std::regex_match(i.name.substr(base.size()), rest)) r.push_back(files::join(dir, i.name));
  };
  if (std::regex_match(n, m, PART_RAR)) matching(m[1], std::regex("\\.part\\d+\\.rar", std::regex::icase));
  else if (std::regex_match(n, m, NUMBERED)) matching(m[1], std::regex("\\.\\d{3,4}"));
  else if (files::ends(n, ".rar")) matching(n.substr(0, n.size() - 4), std::regex("\\.[r-y]\\d{2}", std::regex::icase));
  else if (files::ends(n, ".zip")) matching(n.substr(0, n.size() - 4), std::regex("\\.z\\d{2}", std::regex::icase));
  return r;
}
}
