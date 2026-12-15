#include "cache.hpp"
#include "feed.hpp"
#include <sqlite3.h>
#include <nlohmann/json.hpp>
#include <stdexcept>
#include <vector>
#include <map>

namespace watchtower {
namespace {
using Json = nlohmann::json;
using Id = std::int64_t;

void check(bool valid) {
    if (!valid) throw std::runtime_error("Cache or sync protocol error");
}

class Statement {
    sqlite3_stmt* stmt = nullptr;
public:
    Statement(sqlite3* db, const char* sql) {
        check(sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) == SQLITE_OK);
    }
    Statement(const Statement&) = delete;
    Statement& operator=(const Statement&) = delete;
    ~Statement() { sqlite3_finalize(stmt); }
    void bind(int i, Id value) { check(sqlite3_bind_int64(stmt, i, value) == SQLITE_OK); }
    void bind(int i, const std::string& value) {
        check(sqlite3_bind_text(stmt, i, value.data(), value.size(), SQLITE_TRANSIENT) == SQLITE_OK);
    }
    bool next() {
        int rc = sqlite3_step(stmt);
        check(rc == SQLITE_ROW || rc == SQLITE_DONE);
        return rc == SQLITE_ROW;
    }
    Id number(int i) { return sqlite3_column_int64(stmt, i); }
    std::string text(int i) {
        auto p = sqlite3_column_text(stmt, i);
        check(p != nullptr);
        return reinterpret_cast<const char*>(p);
    }
};

void run(sqlite3* db, const char* sql) {
    check(sqlite3_exec(db, sql, nullptr, nullptr, nullptr) == SQLITE_OK);
}

Id integer(const Json& v) {
    check(v.is_number_integer() && v.get<Id>() >= 0);
    return v.get<Id>();
}

void put(sqlite3* db, const std::string& type, const std::string& key, Id seq, const Json& data) {
    check(data.is_object());
    Statement insert(db, "INSERT OR REPLACE INTO records VALUES(?,?,?,?)");
    insert.bind(1,type);
    insert.bind(2,key);
    insert.bind(3,seq);
    insert.bind(4,data.dump());
    insert.next();
}

void apply(sqlite3* db, const Json& c, Id seq) {
    auto type = c.at("entity").get<std::string>();
    auto key = c.at("key").get<std::string>();
    auto deleted = integer(c.at("deleted"));
    check(deleted <= 1 && !key.empty() && !type.empty());
    if (deleted) {
        Statement del(db, "DELETE FROM records WHERE entity=? AND id=?");
        del.bind(1,type);
        del.bind(2,key);
        del.next();
    } else if (c.contains("patch")) {
        Statement old(db, "SELECT data,seq FROM records WHERE entity=? AND id=?");
        old.bind(1,type);
        old.bind(2,key);
        check(old.next() && old.number(1) >= integer(c.at("content_seq")));
        auto row = Json::parse(old.text(0));
        const auto& patch = c.at("patch");
        check(patch.is_object() && patch.size()==2);
        if (type=="news") {
            row["read_at"] = patch.at("read_at");
            row["revision"] = patch.at("revision");
        } else {
            check(type=="actions");
            row["state"] = patch.at("state");
            row["snoozed_until"] = patch.at("snoozed_until");
        }
        put(db,type,key,seq,row);
    } else {
        put(db,type,key,seq,c.at("record"));
    }
}

// Only read bodies are eligible. Keep the metadata for relations, filters and
// future status patches. Never discard news linked to a pending action.
void retain(sqlite3* db, int days, const Fetch& fetch) {
    run(db, R"sql(
        CREATE TEMP TABLE IF NOT EXISTS protected_news(id TEXT PRIMARY KEY);
        DELETE FROM protected_news;
        INSERT OR IGNORE INTO protected_news SELECT json_extract(data,'$.news_id')
          FROM records WHERE entity='actions' AND json_extract(data,'$.state')='pending';
    )sql");
    Statement rows(db, R"sql(
        SELECT entity,id,seq,
          CASE WHEN entity='news' THEN
            json_extract(data,'$.read_at') IS NOT NULL AND
            id NOT IN (SELECT id FROM protected_news) AND
            julianday(json_extract(data,'$.discovered_at')) < julianday('now')-?
          ELSE
            EXISTS (SELECT 1 FROM records r WHERE r.entity='result_reads' AND r.id=t.id
                    AND json_extract(r.data,'$.read_at') IS NOT NULL) AND
            julianday(json_extract(data,'$.started_at')) < julianday('now')-?
          END,
          json_extract(data,'$._evicted')
        FROM records t WHERE entity IN ('news','results')
    )sql");
    struct Body { std::string type, key; Id seq; };
    std::vector<Body> remove;
    std::map<std::string,std::map<std::string,Id>> need;
    rows.bind(1,days);
    rows.bind(2,days);
    while (rows.next()) {
        bool expired = days > 0 && rows.number(3);
        bool missing = rows.number(4);
        if (expired && !missing) remove.push_back({rows.text(0),rows.text(1),rows.number(2)});
        if (!expired && missing) need[rows.text(0)][rows.text(1)] = rows.number(2);
    }
    for (auto& body : remove) {
        Statement trim(db, R"sql(
          UPDATE records SET data=json_set(json_remove(data,'$.content','$.report','$.diagnostics'),'$._evicted',1)
          WHERE entity=? AND id=?
        )sql");
        trim.bind(1,body.type);
        trim.bind(2,body.key);
        trim.next();
    }
    for (auto& [type, ids] : need) {
        while (!ids.empty()) {
            std::vector<std::string> keys;
            for (auto& pair : ids) {
                keys.push_back(pair.first);
                if (keys.size()==40) break;
            }
            auto page = Json::parse(fetch("bodies?entity="+type,keys));
            check(page.at("items").is_array());
            for (auto& item : page.at("items")) {
                auto key = item.at("id").get<std::string>();
                auto seq = integer(item.at("seq"));
                check(ids.at(key)==seq);
                item.erase("seq");
                put(db,type,key,seq,item);
                ids.erase(key);
            }
            for (auto& key : keys) check(!ids.count(key));
        }
    }
}
}

Cache::Cache(const std::string& path) {
    try {
        check(sqlite3_open(path.c_str(), &db)==SQLITE_OK);
        run(db, R"sql(
          PRAGMA auto_vacuum=FULL;
          PRAGMA secure_delete=ON;
          CREATE TABLE IF NOT EXISTS records(entity TEXT,id TEXT,seq INTEGER,data TEXT,PRIMARY KEY(entity,id));
          CREATE TABLE IF NOT EXISTS sync(id INTEGER PRIMARY KEY,cursor INTEGER,stamp INTEGER);
        )sql");
    } catch (...) {
        sqlite3_close(db);
        throw;
    }
}
Cache::~Cache() { sqlite3_close(db); }

void Cache::sync(const Fetch& fetch, int days, Id now) {
    run(db,"BEGIN IMMEDIATE");
    try {
        Id cursor = 0;
        {
            Statement last(db,"SELECT cursor FROM sync WHERE id=1");
            if (last.next()) cursor=last.number(0);
        }
        for (;;) {
            auto page = Json::parse(fetch("sync?compact=1&limit=40&cursor="+std::to_string(cursor),{}));
            const auto& changes = page.at("changes");
            check(changes.is_array());
            for (auto& change : changes) {
                auto seq = integer(change.at("seq"));
                check(seq > cursor);
                apply(db,change,seq);
                cursor=seq;
            }
            check(integer(page.at("cursor"))==cursor);
            if (!page.at("more").get<bool>()) break;
            check(!changes.empty());
        }
        retain(db,days,fetch);
        Statement save(db,"INSERT OR REPLACE INTO sync VALUES(1,?,?)");
        save.bind(1,cursor);
        save.bind(2,now);
        save.next();
        run(db,"COMMIT");
    } catch (...) {
        sqlite3_exec(db,"ROLLBACK",nullptr,nullptr,nullptr);
        throw;
    }
}

std::string Cache::snapshot(const std::function<void(const std::string&)>& emit) {
    Statement last(db,"SELECT cursor,stamp FROM sync WHERE id=1");
    if (!last.next()) return {};
    Statement rows(db, emit ? "SELECT entity,id,data FROM records ORDER BY seq" :
        "SELECT entity,id,data FROM records WHERE entity IN ('lines','news','actions','results')");
    Id page = 0;
    auto feed = loadFeed([&](Id) {
        auto changes = Json::array();
        while (changes.size()<40 && rows.next()) {
            changes.push_back({{"entity",rows.text(0)},{"key",rows.text(1)},
                               {"record",Json::parse(rows.text(2))},{"deleted",0}});
        }
        bool more = changes.size()==40;
        auto result = Json{{"cursor",++page},{"more",more},{"changes",std::move(changes)}}.dump();
        if (emit) emit(result);
        return result;
    });
    auto json = Json::parse(serialize(feed));
    json["cursor"] = last.number(0);
    json["stamp"] = last.number(1);
    return json.dump();
}
}
