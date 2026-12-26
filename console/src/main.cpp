// Payload Hub's helper on the console: extracts compressed files and installs what is inside.
#include "content.h"
#include "files.h"
#include "installer.h"
#include "jobs.h"
#include "json.h"
#include <arpa/inet.h>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <netinet/in.h>
#include <pthread.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
#ifdef __SCE__
#include <sys/syscall.h>
extern "C" int sceKernelSendNotificationRequest(int, void *, size_t, int);
#endif

#define VERSION 3
#define PORT 8796

void notify(const std::string &text) {
#ifdef __SCE__
  struct { char head[45]; char text[3075]; } r;
  memset(&r, 0, sizeof r);
  snprintf(r.text, sizeof r.text, "%s", text.c_str());
  sceKernelSendNotificationRequest(0, &r, sizeof r, 0);
#else
  printf("notify: %s\n", text.c_str());
  fflush(stdout);
#endif
}

namespace {
void reply(int s, int code, const Json &j) {
  std::string b = j.dump(), h = "HTTP/1.1 " + std::to_string(code) + (code == 200 ? " OK" : " No") + "\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: " + std::to_string(b.size()) + "\r\n\r\n" + b;
  size_t n = 0;
  while (n < h.size()) { ssize_t r = send(s, h.data() + n, h.size() - n, MSG_NOSIGNAL); if (r <= 0) return; n += (size_t)r; }
}
void answer(int s, const std::string &e, Json ok = Json::obj()) { if (e.empty()) reply(s, 200, ok.set("ok", true)); else reply(s, 409, Json::obj().set("ok", false).set("error", e)); }

void serve(int s) {
  std::string q; char c[16384]; size_t head;
  while ((head = q.find("\r\n\r\n")) == std::string::npos) { ssize_t n = recv(s, c, sizeof c, 0); if (n <= 0 || q.size() > 32768) return; q.append(c, (size_t)n); }
  std::string top = q.substr(0, head), low = files::lower(top), body = q.substr(head + 4);
  size_t a = top.find(' '), b = top.find(' ', a + 1);
  if (a == std::string::npos || b == std::string::npos) return;
  std::string method = top.substr(0, a), path = top.substr(a + 1, b - a - 1);
  if (method == "GET" && path == "/api/status") {
    Json i = Json::arr();
    for (auto &x : installer::find()) i.a.push_back(x);
    return reply(s, 200, Json::obj().set("app", "payloadhub").set("version", VERSION).set("places", jobs::places()).set("pid", (int)getpid()).set("busy", jobs::busy()).set("installers", i));
  }
  if (method == "GET" && path == "/api/jobs") return reply(s, 200, Json::obj().set("jobs", jobs::list()));
  // a page open in some browser cannot send this header, so it cannot give orders
  if (method != "POST" || low.find("\r\nx-payload-hub:") == std::string::npos) return reply(s, 404, Json::obj().set("ok", false));
  size_t l = low.find("\r\ncontent-length:"), want = l == std::string::npos ? 0 : strtoul(low.c_str() + l + 17, nullptr, 10);
  if (want > (4u << 20)) return reply(s, 413, Json::obj().set("ok", false));
  while (body.size() < want) { ssize_t n = recv(s, c, sizeof c, 0); if (n <= 0) return; body.append(c, (size_t)n); }
  Json o;
  if (want && !Json::parse(body, o)) return reply(s, 400, Json::obj().set("ok", false).set("error", "json"));
  std::string id = o["id"].text();
  if (path == "/api/jobs") { std::string n, e = jobs::add(o, n); return answer(s, e, Json::obj().set("id", n)); }
  if (path == "/api/password") return answer(s, jobs::password(id, o["password"].text()));
  if (path == "/api/retry") return answer(s, jobs::retry(id, o));
  if (path == "/api/cancel") return answer(s, jobs::cancel(id));
  if (path == "/api/remove") return answer(s, jobs::remove(id));
  // an installation could be writing to the same game
  if (path == "/api/uninstall") return answer(s, jobs::busy() ? "busy" : content::remove(o["title"].text(), o["kind"].text(), o["dir"].text()));
  if (path == "/api/quit") {
    if (jobs::busy()) return answer(s, "busy");
    answer(s, "");
    shutdown(s, SHUT_RDWR); close(s);
    usleep(200000);
    _exit(0);
  }
  reply(s, 404, Json::obj().set("ok", false));
}
void *client(void *p) { int s = (int)(long)p; try { serve(s); } catch (...) {} close(s); return nullptr; }
}

int main() {
  signal(SIGPIPE, SIG_IGN);
#ifdef __SCE__
  syscall(SYS_thr_set_name, -1, "payloadhub.elf");
#endif
  const char *e = getenv("HUB_PORT"), *d = getenv("HUB_DATA");
  int port = e ? atoi(e) : PORT;
  // a new version takes the place of the old one, but never in the middle of its work
  Json j;
  Answer old = http(port, "GET", "/api/status", "", "", 5);
  if (old.status == 200 && Json::parse(old.body, j) && j["app"].text() == "payloadhub") {
    if (http(port, "POST", "/api/quit", "{}", "application/json", 5).status != 200) { notify("Payload Hub is already working"); return 0; }
    sleep(1);
  }
  int s = socket(AF_INET, SOCK_STREAM, 0), on = 1;
  setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &on, sizeof on);
  sockaddr_in a;
  memset(&a, 0, sizeof a);
  a.sin_family = AF_INET; a.sin_port = htons((uint16_t)port); a.sin_addr.s_addr = htonl(INADDR_ANY);
  if (s < 0 || bind(s, (sockaddr *)&a, sizeof a) || listen(s, 16)) { notify("Payload Hub could not start"); return 1; }
  jobs::start(d ? d : "/data/PayloadHub");
  notify("Payload Hub is ready");
  pthread_attr_t t;
  pthread_attr_init(&t); pthread_attr_setstacksize(&t, 1 << 20); pthread_attr_setdetachstate(&t, PTHREAD_CREATE_DETACHED);
  while (true) {
    int k = accept(s, nullptr, nullptr);
    if (k < 0) { usleep(100000); continue; }
    timeval w{20, 0};
    setsockopt(k, SOL_SOCKET, SO_RCVTIMEO, &w, sizeof w); setsockopt(k, SOL_SOCKET, SO_SNDTIMEO, &w, sizeof w);
    pthread_t th;
    if (pthread_create(&th, &t, client, (void *)(long)k)) close(k);
  }
}
