#include "feed.hpp"
#include <cassert>
#include <stdexcept>

int main() {
    int calls = 0;
    auto feed = watchtower::loadFeed([&](std::int64_t cursor) -> std::string {
        ++calls;
        if (!cursor) return R"({"more":true,"cursor":6,"changes":[
            {"key":"old","entity":"news","deleted":0,"record":{"title":"old","content":"text","discovered_at":"2026-01-01","result_id":null,"line_id":null,"read_at":null}},
            {"key":"other","entity":"news","deleted":0,"record":{"title":"hidden","content":"","discovered_at":"2026-01-03","result_id":"r","line_id":null,"read_at":null}},
            {"key":"read","entity":"news","deleted":0,"record":{"read_at":"2026-01-02"}},
            {"key":"a","entity":"actions","deleted":0,"record":{"state":"pending"}},
            {"key":"b","entity":"actions","deleted":0,"record":{"state":"pending","snoozed_until":"2099-01-01"}},
            {"key":"c","entity":"actions","deleted":0,"record":{"state":"pending"}}
        ]})";
        assert(cursor==6);
        return R"({"more":false,"changes":[
            {"key":"r","entity":"results","deleted":0,"record":{"line_id":"l"}},
            {"key":"l","entity":"lines","deleted":0,"record":{"archived":1}},
            {"key":"a","entity":"actions","deleted":0,"record":{"state":"completed"}},
            {"key":"c","entity":"actions","deleted":1},
            {"key":"new","entity":"news","deleted":0,"record":{"title":"new","content":"Новина","discovered_at":"2026-01-02","result_id":null,"line_id":null,"read_at":null}}
        ]})";
    });
    assert(calls==2 && feed.pending==1 && feed.unread.size()==2);
    assert(feed.unread.front().id=="new" && feed.unread.back().id=="old");
    assert(feed.unread.front().content=="Новина");
    assert(watchtower::serialize(feed)==R"({"pending":1,"unread":["new","old"]})");
    try {
        watchtower::loadFeed([](auto){return R"({"changes":[],"cursor":0,"more":true})";});
        return 1;
    } catch (const std::runtime_error&) {}
}
