#include "cache.hpp"
#include <nlohmann/json.hpp>
#include <cassert>
#include <cstdio>
#include <stdexcept>

int main() {
    using watchtower::Cache;
    {
        Cache cache(":memory:");
        cache.sync([](auto,auto){
            return R"({"cursor":10,"more":false,"changes":[
              {"seq":1,"entity":"lines","key":"l","deleted":0,"record":{"archived":0}},
              {"seq":2,"entity":"lines","key":"x","deleted":0,"record":{"archived":1}},
              {"seq":3,"entity":"workers","key":"w","deleted":0,"record":{"line_id":"l","enabled":1,"schedule":{"type":"weekly","time":"12:00","weekdays":[1,1,4,7]}}},
              {"seq":4,"entity":"workers","key":"d","deleted":0,"record":{"line_id":"l","enabled":1,"schedule":"{\"type\":\"daily\",\"time\":\"07:00\"}"}},
              {"seq":5,"entity":"workers","key":"a","deleted":0,"record":{"line_id":"x","enabled":1,"schedule":{"type":"daily","time":"06:00"}}},
              {"seq":6,"entity":"workers","key":"off","deleted":0,"record":{"line_id":"l","enabled":0,"schedule":{"type":"daily","time":"09:00"}}},
              {"seq":7,"entity":"workers","key":"monthly","deleted":0,"record":{"line_id":"l","enabled":1,"schedule":{"type":"monthly","day":1,"time":"09:00"}}},
              {"seq":8,"entity":"workers","key":"once","deleted":0,"record":{"line_id":"l","enabled":1,"schedule":{"type":"once","date":"2027-01-22","time":"08:00"}}},
              {"seq":9,"entity":"workers","key":"bad","deleted":0,"record":{"line_id":"l","enabled":1,"schedule":"?"}},
              {"seq":10,"entity":"workers","key":"late","deleted":0,"record":{"line_id":"l","enabled":1,"schedule":{"type":"monthly","day":21,"time":"06:00"}}}
            ]})";
        },90,1);
        auto summary = [&] {
            return nlohmann::json::parse(cache.snapshot([](auto&){})).at("schedule");
        };
        auto groups = summary();
        for (int day=1;day<=7;++day) {
            const auto& items = groups.at(std::to_string(day));
            bool weekly = day==1 || day==4 || day==7;
            assert(items.size()==(weekly?2:1));
            assert(items.at(0).at("id")=="d" && items.at(0).at("time")=="07:00");
            if (weekly) assert(items.at(1).at("id")=="w");
        }
        assert(groups.at("monthly").at(0).at("day")==1);
        assert(groups.at("monthly").at(1).at("day")==21);
        assert(groups.at("once").at(0).at("date")=="2027-01-22");
        assert(groups.at("other").at(0).at("id")=="bad");
        assert(!nlohmann::json::parse(cache.snapshot()).contains("schedule"));
        cache.sync([](auto,auto){
            return R"({"cursor":11,"more":false,"changes":[
                {"seq":11,"entity":"lines","key":"l","deleted":0,"record":{"archived":1}}
            ]})";
        },90,2);
        assert(summary().empty());
    }
    {
        Cache cache(":memory:");
        cache.sync([](auto,auto) {
            return R"({"cursor":2,"more":false,"changes":[
              {"seq":1,"entity":"results","key":"old","deleted":0,"record":{"line_id":"l","started_at":"2000-01-01T00:00:00Z","summary":"secret summary","report":"old report"}},
              {"seq":2,"entity":"results","key":"new","deleted":0,"record":{"line_id":"l","started_at":"2099-01-01T00:00:00Z","report":"new report"}}
            ]})";
        },0,1);
        auto snapshot = [&]() {
            std::string records;
            cache.snapshot([&](auto page){ records+=page; });
            return records;
        };
        auto data = snapshot();
        assert(data.find("secret summary")==std::string::npos);
        assert(data.find("old report")==std::string::npos);
        assert(data.find("new report")!=std::string::npos);
        assert(data.find("2000-01-01")!=std::string::npos);
        cache.sync([](auto url,auto keys) {
            if (url=="bodies?entity=results") {
                assert(keys.size()==1 && keys.front()=="old");
                return R"({"items":[{"id":"old","seq":1,"line_id":"l","started_at":"2000-01-01T00:00:00Z","report":"restored report"}]})";
            }
            return R"({"cursor":2,"more":false,"changes":[]})";
        },0,2,{},36500);
        assert(snapshot().find("restored report")!=std::string::npos);
        cache.pruneChecks(7);
        assert(snapshot().find("restored report")==std::string::npos);
    }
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
    const std::string mark = R"({"operation_id":"m","kind":"read","key":"n","at":"2026-01-01T00:00:00.000Z"})";
    const std::string done = R"({"operation_id":"d","kind":"complete","key":"a","at":"2026-01-01T00:00:00.000Z"})";
    {
        Cache cache(path);
        cache.sync([](auto,auto){
            return R"({"cursor":2,"more":false,"changes":[
              {"seq":1,"entity":"news","key":"n","deleted":0,"record":{"title":"Test","content":"body","discovered_at":"2026-01-01","read_at":null,"line_id":null,"result_id":null}},
              {"seq":2,"entity":"actions","key":"a","deleted":0,"record":{"news_id":"n","state":"pending","snoozed_until":"2099-01-01"}}
            ]})";
        },0,1);
        cache.enqueue(mark);
        cache.enqueue(done);
        // Duplicate opens keep the first operation and timestamp.
        cache.enqueue(R"({"operation_id":"second","kind":"read","key":"n","at":"2026-01-02T00:00:00.000Z"})");
        try { cache.enqueue(R"({"kind":"snooze","key":"a"})"); return 4; } catch (const std::runtime_error&) {}
    }
    {
        Cache cache(path);
        auto before=cache.snapshot();
        assert(before.find("\"queued\":2")!=std::string::npos);
        assert(before.find("\"unread\":[]")!=std::string::npos);
        assert(before.find("\"pending\":0")!=std::string::npos);
        int sends=0;
        auto send=[&](const std::string& op) {
            ++sends;
            if(op==mark) return R"({"operation_id":"m","outcome":"superseded"})";
            assert(op==done);
            return R"({"operation_id":"d","outcome":"accepted"})";
        };
        try {
            cache.sync([](auto,auto)->std::string{throw std::runtime_error("connection lost");},0,2,send);
            return 5;
        } catch (const std::runtime_error&) {}
        assert(before==cache.snapshot() && sends==2);
        cache.sync([](auto,auto){
            return R"({"cursor":3,"more":false,"changes":[{"seq":3,"entity":"actions","key":"a","deleted":0,"content_seq":2,"patch":{"state":"completed","snoozed_until":null}}]})";
        },0,3,send);
        auto after=cache.snapshot();
        assert(sends==4 && after.find("\"queued\":0")!=std::string::npos);
        assert(after.find("\"unread\":[\"n\"]")!=std::string::npos);
        assert(after.find("\"conflicts\":1")!=std::string::npos);
        cache.sync([](auto,auto){
            return R"({"cursor":4,"more":false,"changes":[{"seq":4,"entity":"news","key":"n","deleted":0,"content_seq":1,"patch":{"read_at":"2026-01-02","revision":2}}]})";
        },0,4);
        cache.enqueue(mark);
        assert(cache.snapshot().find("\"queued\":0")!=std::string::npos);
        try { cache.enqueue(R"({"operation_id":"x","kind":"read","key":"missing","at":"now"})"); return 6; }
        catch (const std::runtime_error&) {}
        cache.sync([](auto url,auto){
            assert(url.find("notes=1")!=std::string::npos);
            return R"({"cursor":6,"more":false,"changes":[
              {"seq":5,"entity":"notes","key":"n","deleted":0,"record":{"archived":0,"task":1,"revision":1}},
              {"seq":6,"entity":"reminders","key":"r","deleted":0,"record":{"next_at":"2030-01-01","note_id":"n"}}
            ]})";
        },0,5);
        cache.enqueue(R"({"operation_id":"f","kind":"finish","key":"r","at":"now","due":"2030-01-01"})");
        cache.enqueue(R"({"operation_id":"t","kind":"task","key":"n","at":"now","revision":1})");
        std::string view;
        cache.snapshot([&](auto page){ view+=page; });
        assert(view.find("\"next_at\":null")!=std::string::npos);
        assert(view.find("\"completed_at\":\"now\"")!=std::string::npos);
    }
    std::remove(path);
}
