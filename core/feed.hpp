#pragma once
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace watchtower {
struct News {
    std::string id, title, content, discoveredAt;
};

struct Feed {
    std::vector<News> unread;
    std::size_t pending = 0;
};

using ReadPage = std::function<std::string(std::int64_t cursor)>;
Feed loadFeed(const ReadPage& readPage);
std::string serialize(const Feed& feed);
}
