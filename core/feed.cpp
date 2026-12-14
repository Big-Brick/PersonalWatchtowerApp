#include "feed.hpp"
#include <algorithm>
#include <stdexcept>
#include <unordered_map>
#include <unordered_set>
#include <nlohmann/json.hpp>

namespace watchtower {
using Json = nlohmann::json;

Feed loadFeed(const ReadPage& readPage) {
    struct Item { News news; std::string line; std::string result; };
    std::unordered_map<std::string, Item> unread;
    std::unordered_map<std::string, std::string> resultLines;
    std::unordered_set<std::string> archived, pending;
    std::int64_t cursor = 0;
    while (true) {
        const auto page = Json::parse(readPage(cursor));
        const auto& changes = page.at("changes");
        if (!changes.is_array()) throw std::runtime_error("Invalid page");
        for (const auto& change : changes) {
            const auto entity = change.at("entity").get<std::string>();
            const auto key = change.at("key").get<std::string>();
            const bool deleted = change.at("deleted").get<int>() != 0;
            if (entity == "actions") {
                if (!deleted && change.at("record").at("state") == "pending")
                    pending.insert(key);
                else pending.erase(key);
            } else if (entity == "lines") {
                if (!deleted && change.at("record").at("archived") == 1)
                    archived.insert(key);
                else archived.erase(key);
            } else if (entity == "results") {
                if (deleted) resultLines.erase(key);
                else resultLines[key] = change.at("record").at("line_id").get<std::string>();
            } else if (entity == "news") {
                if (deleted || !change.at("record").at("read_at").is_null()) {
                    unread.erase(key);
                    continue;
                }
                const auto& row = change.at("record");
                auto optionalId = [&](const char* name) {
                    return row.at(name).is_null() ? std::string{} : row.at(name).get<std::string>();
                };
                unread[key] = {{key, row.at("title"), row.at("content"), row.at("discovered_at")},
                               optionalId("line_id"), optionalId("result_id")};
            }
        }
        if (!page.at("more").get<bool>()) break;
        auto next = page.at("cursor").get<std::int64_t>();
        if (next <= cursor) throw std::runtime_error("Invalid cursor");
        cursor = next;
    }
    Feed feed;
    feed.pending = pending.size();
    for (auto& entry : unread) {
        auto& item = entry.second;
        const auto parent = resultLines.find(item.result);
        const auto& line = parent == resultLines.end() ? item.line : parent->second;
        if (!archived.count(line)) feed.unread.push_back(std::move(item.news));
    }
    std::sort(feed.unread.begin(), feed.unread.end(), [](const News& a, const News& b) {
        return a.discoveredAt == b.discoveredAt ? a.id > b.id : a.discoveredAt > b.discoveredAt;
    });
    return feed;
}

std::string serialize(const Feed& feed) {
    auto items = Json::array();
    for (const auto& item : feed.unread)
        items.push_back({{"title",item.title},{"content",item.content},{"date",item.discoveredAt}});
    return Json{{"unread",std::move(items)},{"pending",feed.pending}}.dump();
}
}
