#pragma once
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

/** The 7-Zip engine, reduced to what the console needs. */
namespace archive {
/** PASSWORD: it is locked and none was given. WRONG: the one given does not open it, or the data is damaged and locked, which looks the same. */
enum Result { OK, PASSWORD, WRONG, MISSING_PART, DAMAGED, UNSUPPORTED, NOT_ARCHIVE, SPACE, WRITE_ERROR, MEMORY, CANCELED };
const char *code(Result r);

struct Info { uint64_t unpacked = 0; uint64_t largest = 0; bool sizeKnown = true; bool locked = false; bool proven = false; /* the password opened something to its end, so it is the right one */ std::string missing; /* the part that is not there, when the file says so */ };
/** Says how much was written; answers false to stop. */
using Progress = std::function<bool(uint64_t done, uint64_t total, const std::string &file)>;

/** Opens it and, when it is locked, tries the password on real data without writing anything. */
Result check(const std::string &first, const std::string &password, Info &info, const std::function<bool()> &alive);
/** With [proven], locked data that fails is damaged: another password would not help. */
Result extract(const std::string &first, const std::string &password, const std::string &dir, bool proven, const Progress &progress);
/** True for the file that opens a compressed set, false for the other parts and for anything else. */
bool opens(const std::string &name);
/** Every file of the same set as [first] in its folder. */
std::vector<std::string> parts(const std::string &first);
}
