#pragma once
#include "pkg.h"
#include <functional>
#include <string>

/** The programs on this console that install packages. The phone uses the same names. */
namespace installer {
/** Names of the ones that answer now, best first. OnionHEN and HyperHEN share one installer, told apart by their folder. */
std::vector<std::string> find();
/** True when it says for sure that an installation ended. */
bool sure(const std::string &by);
/** Installs one package and waits for the end. Changes state, percent and error of [p]; [tick] answers false to stop waiting. */
void install(const std::string &by, Pkg &p, const std::function<bool()> &tick);
}
/** One request to this same console. Status 0 means that nobody answered. */
struct Answer { int status = 0; std::string body; };
Answer http(int port, const std::string &method, const std::string &path, const std::string &body, const std::string &type, int seconds);
