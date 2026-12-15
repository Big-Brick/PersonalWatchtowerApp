#include "cache.hpp"
#include <cassert>
#include <cstdio>
#include <stdexcept>

int main() {
    using watchtower::Cache;
    const char* path = "test.db";
    std::remove(path);
    {
        Cache cache(path);
        assert(cache.snapshot().empty());
        cache.sync([](auto url, auto) {
            assert(url.find("cursor=0")!=std::string::npos);
            return R"({"cursor":5,"more":false,"changes":[
              {"seq":1,"entity":"news","key":"n","deleted":0,"record":{"title":"N","content":"Body","discovered_at":"2001-01-01","read_at":null,"line_id":null,"result_id":null}},
              {"seq":2,"entity":"actions","key":"a","deleted":0,"record":{"news_id":"n","state":"pending","title":"Keep"}},
              {"seq":3,"entity":"results","key":"r","deleted":0,"record":{"line_id":"l","report":"Old","started_at":"2000-01-01"}},
              {"seq":4,"entity":"result_reads","key":"r","deleted":0,"record":{"read_at":"today"}},
              {"seq":5,"entity":"lines","key":"l","deleted":0,"record":{"archived":0}}
            ]})";
        },90,100);
    }
    {
        Cache cache(path);
        auto records = [&]() {
            std::string result;
            cache.snapshot([&](auto s){result+=s;});
            return result;
        };
        auto before = cache.snapshot();
        assert(before.find("\"unread\":[\"n\"]")!=std::string::npos);
        assert(records().find("Old")==std::string::npos);
        assert(records().find("Body")!=std::string::npos);
        try {
            cache.sync([](auto url,auto) {
                if (url.find("cursor=5")!=std::string::npos)
                    return R"({"cursor":7,"more":true,"changes":[{"seq":7,"entity":"news","key":"n","deleted":1}]})";
                throw std::runtime_error("offline");
            },90,200);
            return 1;
        } catch (const std::runtime_error&) {}
        assert(cache.snapshot()==before);
        cache.sync([](auto url,auto) {
            assert(url.find("cursor=5")!=std::string::npos);
            return R"({"cursor":8,"more":false,"changes":[{"seq":8,"entity":"news","key":"n","deleted":0,"content_seq":1,"patch":{"read_at":"today","revision":2}}]})";
        },90,300);
        assert(records().find("Body")!=std::string::npos);
        cache.sync([](auto,auto) {
            return R"({"cursor":9,"more":false,"changes":[{"seq":9,"entity":"actions","key":"a","deleted":0,"content_seq":2,"patch":{"state":"completed","snoozed_until":null}}]})";
        },90,400);
        assert(records().find("Body")==std::string::npos && records().find("Keep")!=std::string::npos);
        cache.sync([](auto url,auto keys) {
            if (url=="bodies?entity=news") {
                assert(keys.size()==1 && keys.front()=="n");
                return R"({"items":[{"id":"n","seq":10,"title":"N","content":"Restored","discovered_at":"2001-01-01","read_at":null,"line_id":null,"result_id":null}]})";
            }
            return R"({"cursor":11,"more":false,"changes":[{"seq":10,"entity":"news","key":"n","deleted":0,"content_seq":1,"patch":{"read_at":null,"revision":3}},{"seq":11,"entity":"actions","key":"a","deleted":1}]})";
        },90,500);
        assert(records().find("Restored")!=std::string::npos && records().find("Keep")==std::string::npos);
        cache.sync([](auto url,auto) {
            assert(url.find("cursor=11")!=std::string::npos);
            return R"({"cursor":11,"more":false,"changes":[]})";
        },90,600);
        try {
            cache.sync([](auto,auto) {return R"({"cursor":20,"more":false,"changes":[]})";},90,700);
            return 2;
        } catch (const std::runtime_error&) {}
        assert(cache.snapshot().find("\"stamp\":600")!=std::string::npos);
    }
    std::remove(path);
}
