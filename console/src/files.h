#pragma once
#include <cstdint>
#include <string>
#include <vector>

/** Small file helpers. Everything here works on whole paths. */
namespace files {
struct Item { std::string name; bool dir; bool link; int64_t size; };
std::vector<Item> list(const std::string &dir);
int64_t size(const std::string &path); // -1 when it is not a file
bool isDir(const std::string &path);
bool exists(const std::string &path);
bool mkdirs(const std::string &path);
/** Never follows a link out of the folder. */
bool removeAll(const std::string &path);
/** Renames, or copies and then deletes when the two are on different drives. */
bool move(const std::string &from, const std::string &to);
bool mounted(const std::string &path);
int64_t freeSpace(const std::string &path);
std::string name(const std::string &path);
std::string parent(const std::string &path);
std::string join(const std::string &a, const std::string &b);
/** A name that is not taken yet, by adding (2), (3)... */
std::string freeName(const std::string &path);
std::string lower(std::string s);
bool ends(const std::string &s, const char *suffix);
bool readAt(const std::string &path, uint64_t at, size_t n, std::string &out);
bool save(const std::string &path, const std::string &data);
}
