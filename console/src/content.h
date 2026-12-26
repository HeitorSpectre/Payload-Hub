#pragma once
#include <string>

/** Updates and extra content of installed games. */
namespace content {
/** [kind] is "patch" or "dlc"; [dir] is the folder of the extra content. Answers an empty text, or the reason for saying no. */
std::string remove(const std::string &title, const std::string &kind, const std::string &dir);
}
