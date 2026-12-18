package ua.bigbrick.watchtower;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

final class Catalog {
    static final Map<String, String> sections = new LinkedHashMap<>();
    static {
        sections.put("news", "Новини");
        sections.put("notes", "Нотатки");
        sections.put("lines", "Лінії");
        sections.put("instructions", "Інструкції");
        sections.put("workers", "Воркери");
        sections.put("results", "Перевірки");
        sections.put("facts", "Факти");
        sections.put("links", "Джерела");
        sections.put("jobs", "Завдання");
        sections.put("instruction_versions", "Версії інструкцій");
        sections.put("config", "Налаштування");
        sections.put("executions", "Запуски");
        sections.put("invocations", "Виклики");
        sections.put("dispatches", "Розподіл перевірок");
        sections.put("worker_automations", "Автоматизації воркерів");
        sections.put("content_changes", "Історія змін");
        sections.put("tasks", "Архів завдань");
        sections.put("runs", "Архів перевірок");
        sections.put("sources", "Архів джерел");
        sections.put("settings", "Архів налаштувань");
    }

    static final class Entry {
        final String type, key;
        final JSONObject data;
        Entry(String type, String key, JSONObject data) {
            this.type = type;
            this.key = key;
            this.data = data;
        }
        String get(String field) { return data.isNull(field) ? "" : data.optString(field); }
        String first(String... fields) {
            for (String field : fields) if (!get(field).isEmpty()) return get(field);
            return "";
        }
        boolean is(String field) { return data.optInt(field) == 1 || data.optBoolean(field); }
    }

    private final Map<String, Map<String, Entry>> tables = new HashMap<>();
    final Map<String,Entry> older = new HashMap<>();
    long boundary;

    void addHistory(Collection<Entry> checks, long from) {
        Map<String,Entry> results = tables.computeIfAbsent("results", ignored -> new LinkedHashMap<>());
        for (Entry entry : checks) results.put(entry.key,entry);
        boundary = from;
    }

    boolean hasOlder() {
        for (String key : older.keySet()) if (find("results",key)==null) return true;
        return false;
    }

    void clearHistory() {
        Map<String,Entry> results = tables.get("results");
        if (results != null) results.keySet().removeAll(older.keySet());
        boundary = 0;
    }

    static long started(Entry entry) {
        try { return Instant.parse(entry.get("started_at")).toEpochMilli(); }
        catch (java.time.DateTimeException ignored) { return Long.MIN_VALUE; }
    }

    JSONObject scheduleGroups = new JSONObject();

    JSONArray group(String name) {
        JSONArray items = scheduleGroups.optJSONArray(name);
        return items == null ? new JSONArray() : items;
    }

    private final Set<String> unread = new HashSet<>();
    void accept(JSONObject page) throws JSONException {
        JSONArray changes = page.getJSONArray("changes");
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            String type = change.getString("entity");
            String key = change.getString("key");
            Map<String, Entry> table = tables.computeIfAbsent(type, ignored -> new LinkedHashMap<>());
            if (change.getInt("deleted") == 1) table.remove(key);
            else {
                Entry entry = new Entry(type,key,change.getJSONObject("record"));
                if (type.equals("results") && entry.is("_evicted")) older.put(key,entry);
                else table.put(key,entry);
            }
        }
    }

    void index(JSONArray ids) throws JSONException {
        for (int i = 0; i < ids.length(); i++) unread.add(ids.getString(i));
    }

    Collection<Entry> rows(String type) {
        return tables.getOrDefault(type, Collections.emptyMap()).values();
    }

    Entry find(String type, String id) {
        return tables.getOrDefault(type, Collections.emptyMap()).get(id);
    }

    Entry line(Entry e) {
        if (e.type.equals("lines")) return e;
        Entry parent = find("news", e.get("news_id"));
        if (parent != null) e = parent;
        Entry result = find("results", e.get("result_id"));
        if (result == null) result = older.get(e.get("result_id"));
        return find("lines", result == null ? e.get("line_id") : result.get("line_id"));
    }

    boolean unread(Entry e) {
        if (e.type.equals("results")) {
            Entry state = find("result_reads", e.key);
            return state == null || state.get("read_at").isEmpty();
        }
        return unread.contains(e.key);
    }

    // Older Android time-zone databases may only know Kyiv by its old spelling.
    static final ZoneId KYIV = ZoneId.of(ZoneId.getAvailableZoneIds().contains("Europe/Kyiv")
            ? "Europe/Kyiv" : "Europe/Kiev");

    static String date(String value) {
        try {
            return DateTimeFormatter.ofPattern("dd.MM.yyyy  HH:mm")
                .withZone(KYIV).format(Instant.parse(value));
        } catch (java.time.DateTimeException ignored) { return value; }
    }

    static String schedule(Entry entry) {
        try {
            JSONObject s = new JSONObject(entry.get("schedule"));
            String when;
            switch (s.optString("type")) {
                case "daily": when = "Щодня"; break;
                case "once": when = s.optString("date"); break;
                case "monthly": when = "Щомісяця, " + s.optInt("day") + " числа"; break;
                case "weekly":
                    String[] days = {"", "Пн","Вт","Ср","Чт","Пт","Сб","Нд"};
                    List<String> selected = new ArrayList<>();
                    JSONArray weekdays = s.getJSONArray("weekdays");
                    for (int i=0; i<weekdays.length(); i++) {
                        int day = weekdays.optInt(i);
                        if (day >= 1 && day <= 7) selected.add(days[day]);
                    }
                    when = String.join(", ", selected);
                    break;
                default: return entry.get("schedule");
            }
            return when + " · " + s.optString("time") + " (Київ)";
        } catch (JSONException ignored) { return entry.get("schedule"); }
    }

    String title(Entry e) {
        String title = e.first("title","instruction_title","text","key","entity","url");
        if (e.type.equals("workers")) {
            Entry instruction = find("instructions",e.get("instruction_id"));
            if (instruction != null) title = title(instruction);
        }
        if (title.isEmpty()) title = sections.get(e.type) + " · " + e.key;
        if (e.type.equals("instruction_versions")) title += " · v" + e.get("version");
        return title;
    }

    String time(Entry e) {
        return e.first("discovered_at","started_at","claimed_at","captured_at","changed_at",
                "recorded_at","timestamp","updated_at","created_at","published_at");
    }

    static boolean snoozed(Entry e) {
        try { return Instant.parse(e.get("snoozed_until")).isAfter(Instant.now()); }
        catch (java.time.DateTimeException ignored) { return false; }
    }

    String status(Entry e) {
        switch (e.type) {
            case "news": return e.get("read_at").isEmpty() ? "Непрочитано" : "Прочитано";
            case "lines": return e.is("archived") ? "Архів" : e.get("category");
            case "workers": return e.is("enabled") ? "Увімкнено" : "Вимкнено";
            case "notes": return ("agent".equals(e.get("origin")) ? "Агент" : "Моя") + (e.is("archived") ? " · Архів" : "");
            case "results": return (unread(e) ? "Непрочитано · " : "") + e.get("status");
            default: return e.first("state","status","phase","classification");
        }
    }

    String summary(Entry e) {
        if (e.type.equals("workers")) return schedule(e);
        return e.first("summary","description","content","value","error","last_error","url","run_status");
    }
}
