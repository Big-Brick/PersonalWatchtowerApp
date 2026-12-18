#pragma once
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

struct sqlite3;
namespace watchtower {
using Fetch = std::function<std::string(const std::string&, const std::vector<std::string>&)>;

using Send = std::function<std::string(const std::string&)>;

class Cache {
    int conflicts = 0;
    sqlite3* db = nullptr;
public:
    explicit Cache(const std::string& path);
    ~Cache();
    Cache(const Cache&) = delete;
    Cache& operator=(const Cache&) = delete;
    void enqueue(const std::string& operation);
    void pruneChecks(int checkDays);
    void sync(const Fetch& fetch, int days, std::int64_t now, const Send& send = {}, int checkDays = 30);
    std::string snapshot(const std::function<void(const std::string&)>& emit = {});
};
}
