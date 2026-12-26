#pragma once
#include "json.h"
#include <string>

/** The work the phone hands over. It goes on by itself, whether the phone is there or not. */
namespace jobs {
/** [data] is our own folder on the console. */
void start(const std::string &data);
Json list();
/** Where game folders can go: the console and each drive connected now. */
Json places();
bool busy();
/** Each of these answers an empty text, or the reason for saying no. */
std::string add(const Json &order, std::string &id);
std::string password(const std::string &id, const std::string &password);
std::string retry(const std::string &id, const Json &order);
std::string cancel(const std::string &id);
/** Also throws away what was extracted and not installed. The compressed files stay. */
std::string remove(const std::string &id);
}
void notify(const std::string &text);
