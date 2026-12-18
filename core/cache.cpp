#include "cache.hpp"
#include <algorithm>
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

// Only read news can expire. Checks have their own retention regardless of read state.
void retain(sqlite3* db, int days, int checkDays, const Fetch& fetch) {
    run(db, R"sql(
        CREATE TEMP TABLE IF NOT EXISTS protected_news(id TEXT PRIMARY KEY);
        DELETE FROM protected_news;
        INSERT OR IGNORE INTO protected_news SELECT json_extract(x.data,'$.news_id')
          FROM records x JOIN records n ON n.entity='notes' AND n.id=json_extract(x.data,'$.note_id')
          WHERE x.entity='note_news' AND json_extract(n.data,'$.archived')=0;
        INSERT OR IGNORE INTO protected_news SELECT json_extract(data,'$.news_id')
          FROM records WHERE entity='actions' AND json_extract(data,'$.state')='pending';
    )sql");
    Statement rows(db, R"sql(
        SELECT entity,id,seq,
          CASE WHEN entity='news' THEN
            json_extract(data,'$.read_at') IS NOT NULL AND
            id NOT IN (SELECT id FROM protected_news) AND
            julianday(json_extract(data,'$.discovered_at')) < julianday('now')-?
          ELSE coalesce(julianday(json_extract(data,'$.started_at')),0) < julianday('now')-?
          END,
          json_extract(data,'$._evicted')
        FROM records t WHERE entity IN ('news','results')
    )sql");
    struct Body { std::string type, key; Id seq; };
    std::vector<Body> remove;
    std::map<std::string,std::map<std::string,Id>> need;
    rows.bind(1,days);
    rows.bind(2,checkDays);
    while (rows.next()) {
        bool expired = (rows.text(0)=="results" || days > 0) && rows.number(3);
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

// Times in the stored rules are Kyiv wall times. The next due instant can be
// overdue, so use the recurrence itself for the weekly plan.
Json scheduleSummary(sqlite3* db) {
    Statement plans(db, R"sql(
        WITH active AS (
            SELECT w.id, json_extract(w.data,'$.schedule') AS rule
            FROM records w JOIN records l
              ON l.entity='lines' AND l.id=json_extract(w.data,'$.line_id')
            WHERE w.entity='workers' AND json_extract(w.data,'$.enabled')=1
              AND json_extract(l.data,'$.archived')=0
        ), valid AS (
            SELECT id, CASE WHEN json_valid(rule) THEN rule ELSE '{}' END AS plan
            FROM active
        )
        SELECT id, plan FROM valid
        ORDER BY json_extract(plan,'$.date'),json_extract(plan,'$.day'),
                 json_extract(plan,'$.time'),id
    )sql");
    Json groups = Json::object();
    while (plans.next()) {
        auto id = plans.text(0);
        auto plan = Json::parse(plans.text(1),nullptr,false);
        if (!plan.is_object() || !plan.contains("time") || !plan["time"].is_string()) {
            groups["other"].push_back({{"id",id}});
            continue;
        }
        auto& kind = plan["type"];
        Json item = {{"id",id},{"time",plan["time"]}};
        if (kind=="daily" || (kind=="weekly" && plan["weekdays"].is_array())) {
            const bool daily = kind=="daily";
            item["daily"]=daily;
            bool placed=false;
            for (int day=1;day<=7;++day) {
                auto& days=plan["weekdays"];
                if (daily || std::find(days.begin(),days.end(),day)!=days.end()) {
                    groups[std::to_string(day)].push_back(item);
                    placed=true;
                }
            }
            if (!placed) groups["other"].push_back(item);
        } else if (kind=="monthly" && plan["day"].is_number_integer()) {
            item["day"]=plan["day"];
            groups["monthly"].push_back(item);
        } else if (kind=="once" && plan["date"].is_string()) {
            item["date"]=plan["date"];
            groups["once"].push_back(item);
        } else groups["other"].push_back(item);
    }
    return groups;
}
}

Cache::Cache(const std::string& path) {
    try {
        check(sqlite3_open(path.c_str(), &db)==SQLITE_OK);
        run(db, R"sql(
          PRAGMA auto_vacuum=FULL;
          PRAGMA secure_delete=ON;
          CREATE TABLE IF NOT EXISTS records(entity TEXT,id TEXT,seq INTEGER,data TEXT,PRIMARY KEY(entity,id));
          CREATE TABLE IF NOT EXISTS outbox(entity TEXT,id TEXT,payload TEXT NOT NULL,PRIMARY KEY(entity,id));
          CREATE TABLE IF NOT EXISTS sync(id INTEGER PRIMARY KEY,cursor INTEGER,stamp INTEGER);
        )sql");
    } catch (...) {
        sqlite3_close(db);
        throw;
    }
}
Cache::~Cache() { sqlite3_close(db); }

void Cache::enqueue(const std::string& operation) {
    auto op = Json::parse(operation);
    auto key = op.at("key").get<std::string>();
    bool news = op.at("kind")=="read";
    bool finish = op.at("kind")=="finish", task = op.at("kind")=="task";
    check(news || finish || task || op.at("kind")=="complete");
    check(!op.at("operation_id").get<std::string>().empty() && !op.at("at").get<std::string>().empty());
    Statement queue(db, R"sql(
        INSERT OR IGNORE INTO outbox SELECT entity,id,? FROM records WHERE entity=? AND id=?
          AND ((entity='news' AND json_extract(data,'$.read_at') IS NULL)
            OR (entity='actions' AND json_extract(data,'$.state')='pending')
            OR (entity='reminders' AND json_extract(data,'$.next_at')=json_extract(?1,'$.due'))
            OR (entity='notes' AND json_extract(data,'$.task')=1 AND json_extract(data,'$.archived')=0
                AND json_extract(data,'$.completed_at') IS NULL
                AND json_extract(data,'$.revision')=json_extract(?1,'$.revision')))
    )sql");
    queue.bind(1,operation);
    queue.bind(2,news?"news":finish?"reminders":task?"notes":"actions");
    queue.bind(3,key);
    queue.next();
    // The user can open cached news while sync is in flight. Another device
    // or an earlier tap may already have marked it by the time we get here.
    if (news && sqlite3_changes(db)==0) {
        Statement existing(db, R"sql(
            SELECT 1 FROM records WHERE entity='news' AND id=? AND
              (json_extract(data,'$.read_at') IS NOT NULL OR EXISTS (
                SELECT 1 FROM outbox WHERE entity='news' AND id=records.id))
        )sql");
        existing.bind(1,key);
        check(existing.next());
        return;
    }
    check(sqlite3_changes(db)==1);
}

// A compact index supports date paging and the news -> line relationship.
void Cache::pruneChecks(int checkDays) {
    check(checkDays > 0);
    Statement prune(db, R"sql(
        UPDATE records SET data=json_object(
            'line_id',json_extract(data,'$.line_id'),
            'started_at',json_extract(data,'$.started_at'),
            '_seq',seq,'_index',1,'_evicted',1)
        WHERE entity='results' AND json_extract(data,'$._index') IS NOT 1
          AND coalesce(julianday(json_extract(data,'$.started_at')),0) < julianday('now')-?
    )sql");
    prune.bind(1,checkDays);
    prune.next();
}

void Cache::sync(const Fetch& fetch, int days, Id now, const Send& send, int checkDays) {
    run(db,"BEGIN IMMEDIATE");
    try {
        // A retry after an ambiguous network failure sends the same operation IDs.
        // Retire them only together with the authoritative server snapshot.
        int skipped = 0;
        {
            Statement pending(db,"SELECT payload FROM outbox ORDER BY rowid");
            while (pending.next()) {
                auto payload = pending.text(0);
                auto receipt = Json::parse(send(payload));
                check(receipt.at("operation_id")==Json::parse(payload).at("operation_id"));
                auto outcome = receipt.at("outcome");
                check(outcome=="accepted" || outcome=="superseded" || outcome=="deleted");
                if (outcome!="accepted") ++skipped;
            }
        }
        run(db,"DELETE FROM outbox");
        // A pre-notes client might already have advanced past the migration.
        // Bootstrap once, in the same transaction as the old outbox receipts.
        {
            Statement version(db,"PRAGMA user_version");
            check(version.next());
            if (version.number(0)==0)
                run(db,"DELETE FROM records; DELETE FROM sync; PRAGMA user_version=1;");
        }
        Id cursor = 0;
        {
            Statement last(db,"SELECT cursor FROM sync WHERE id=1");
            if (last.next()) cursor=last.number(0);
        }
        for (;;) {
            auto page = Json::parse(fetch("sync?compact=1&notes=1&limit=40&cursor="+std::to_string(cursor),{}));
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
        pruneChecks(checkDays);
        retain(db,days,checkDays,fetch);
        Statement save(db,"INSERT OR REPLACE INTO sync VALUES(1,?,?)");
        save.bind(1,cursor);
        save.bind(2,now);
        save.next();
        run(db,"COMMIT");
        conflicts = skipped;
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
    // Pending marks are a view over unchanged server records, never a new cursor.
    std::map<std::pair<std::string,std::string>,std::string> marks;
    Statement pending(db,"SELECT entity,id,json_extract(payload,'$.at') FROM outbox");
    while (pending.next()) marks[{pending.text(0),pending.text(1)}] = pending.text(2);
    Id page = 0;
    auto feed = loadFeed([&](Id) {
        auto changes = Json::array();
        while (changes.size()<40 && rows.next()) {
            auto type = rows.text(0), key = rows.text(1);
            auto data = Json::parse(rows.text(2));
            auto mark = marks.find({type,key});
            if (mark!=marks.end()) {
                if (type=="news") data["read_at"]=mark->second;
                else if (type=="reminders") data["next_at"]=nullptr;
                else if (type=="notes") data["completed_at"]=mark->second;
                else {
                    data["state"]="completed";
                    data["snoozed_until"]=nullptr;
                }
                data["_queued"]=1;
            }
            changes.push_back({{"entity",type},{"key",key},{"record",std::move(data)},{"deleted",0}});
        }
        bool more = changes.size()==40;
        auto result = Json{{"cursor",++page},{"more",more},{"changes",std::move(changes)}}.dump();
        if (emit) emit(result);
        return result;
    });
    auto json = Json::parse(serialize(feed));
    if (emit) json["schedule"] = scheduleSummary(db);
    json["cursor"] = last.number(0);
    json["queued"] = marks.size();
    json["conflicts"] = conflicts;
    json["stamp"] = last.number(1);
    return json.dump();
}
}
