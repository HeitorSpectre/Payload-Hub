#pragma once
#include <cstdint>
#include <string>
#include <vector>

/** What a package says about itself. [kind] is the order of installation: the game, its update, its extras. */
struct Pkg {
  enum Kind { GAME, PATCH, EXTRA };
  std::string path, title, id, titleId, version, console;
  Kind kind = GAME;
  int64_t size = 0;
  /** waiting, installing, done, handed (the console went on alone), failed, skipped */
  std::string state = "waiting", error;
  int percent = 0;
  bool original = false; // a file of the owner, not one of ours
};
bool readPkg(const std::string &path, Pkg &out);
/** Games stay together; inside each one the game goes first, then the updates from old to new, then the extras. */
void sortPkgs(std::vector<Pkg> &list);
int compareVersions(const std::string &a, const std::string &b);
