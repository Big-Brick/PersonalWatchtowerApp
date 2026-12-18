package ua.bigbrick.watchtower;

import android.content.Context;
import java.io.File;
import java.security.MessageDigest;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

final class Client {
    static { System.loadLibrary("watchtower"); }
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    static final String SITE = "https://personal-watchtower.bigbrick.chatgpt.site";
    private final String token, gateway;
    private Catalog catalog;

    private final Context context;
    private final byte[] path;

    Client(Context context, String credentials) throws Exception {
        this.context = context.getApplicationContext();
        JSONObject data = new JSONObject(credentials);
        token = data.getString("token");
        gateway = data.getString("gateway_token");
        if (!token.matches("[a-f0-9-]{72}") || !gateway.matches("[!-~]+"))
            throw new JSONException("Invalid credentials");
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        String name = "tower-" + android.util.Base64.encodeToString(digest, 11) + ".db";
        path = new File(context.getNoBackupFilesDir(), name).getPath().getBytes(StandardCharsets.UTF_8);
    }

    static void clear(Context context) {
        ReminderAlarms.clear(context);
        File[] files = context.getNoBackupFilesDir().listFiles();
        if (files != null) for (File file : files)
            if (file.getName().startsWith("tower-")) file.delete();
    }

    static int checkDays(Context context) {
        return context.getSharedPreferences("cache",0).getInt("checkDays",30);
    }

    // Read historical reports directly into memory. Never pass them to SQLite.
    java.util.List<Catalog.Entry> history(java.util.List<String> ids) throws Exception {
        java.util.List<Catalog.Entry> entries = new java.util.ArrayList<>();
        for (int start=0; start<ids.size(); start+=40) {
            StringBuilder url = new StringBuilder("bodies?entity=results");
            java.util.Set<String> batch = new java.util.HashSet<>(
                    ids.subList(start, Math.min(start+40,ids.size())));
            for (String id : batch) url.append("&key=").append(android.net.Uri.encode(id));
            JSONArray items = new JSONObject(new String(fetch(url.toString()),StandardCharsets.UTF_8))
                    .getJSONArray("items");
            for (int i=0; i<items.length(); i++) {
                JSONObject row = items.getJSONObject(i);
                String id = row.getString("id");
                if (!batch.remove(id)) throw new IOException("Unexpected check");
                row.remove("seq");
                entries.add(new Catalog.Entry("results",id,row));
            }
            if (!batch.isEmpty()) throw new IOException("Missing checks");
        }
        return entries;
    }

    static int retention(Context context) {
        return context.getSharedPreferences("cache",0).getInt("days",90);
    }

    static final class Denied extends IOException {}
    static final class Feed {
        final JSONArray news;
        int soon, deadlines;
        final int pending, queued, conflicts;
        final long stamp, cursor;
        Feed(JSONObject result) throws JSONException {
            news = result.getJSONArray("unread");
            pending = result.getInt("pending");
            queued = result.getInt("queued");
            conflicts = result.getInt("conflicts");
            stamp = result.getLong("stamp");
            cursor = result.getLong("cursor");
        }
    }

    private native byte[] load(byte[] path, boolean sync, boolean catalog, int days, int checkDays, long now)
            throws IOException, JSONException;

    Feed read(Catalog target, boolean sync) throws Exception {
        catalog = target == null ? new Catalog() : target;
        try {
            byte[] data = load(path,sync,true,retention(context),checkDays(context),System.currentTimeMillis());
            if (data == null) return null;
            JSONObject result = new JSONObject(new String(data, StandardCharsets.UTF_8));
            Feed feed = new Feed(result);
            if (target != null) {
                target.index(feed.news);
                target.scheduleGroups = result.getJSONObject("schedule");
            }
            ReminderAlarms.refresh(context,catalog,feed);
            return feed;
        } finally {
            catalog = null;
        }
    }

    private void accept(byte[] page) throws JSONException {
        catalog.accept(new JSONObject(new String(page, StandardCharsets.UTF_8)));
    }

    private native void queue(byte[] path, byte[] operation) throws IOException;

    static String iso(long millis) {
        return new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter()
                .format(java.time.Instant.ofEpochMilli(millis));
    }

    private static JSONObject operation(String kind, String key, long at) throws JSONException {
        return new JSONObject().put("operation_id", java.util.UUID.randomUUID().toString())
                .put("kind", kind).put("key", key).put("at", iso(at));
    }

    void mark(String kind, Catalog.Entry entry, long at) throws Exception {
        JSONObject op = operation(kind,entry.key,at);
        if ("finish".equals(kind)) op.put("due",entry.get("next_at"));
        if ("task".equals(kind)) op.put("revision",entry.data.getInt("revision"));
        queue(path,op.toString().getBytes(StandardCharsets.UTF_8));
    }

    JSONObject command(JSONObject data) throws Exception {
        return new JSONObject(new String(request("notes",data.toString().getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8));
    }

    JSONObject schedule(JSONObject data) throws Exception {
        return new JSONObject(new String(request("worker-schedule",data.toString().getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8));
    }

    private byte[] post(byte[] payload) throws IOException {
        return request("operations",payload);
    }

    private byte[] fetch(String request) throws IOException {
        return request(request,null);
    }

    private byte[] request(String request, byte[] payload) throws IOException {
        URL url = new URL(SITE + "/api/client/v1/" + request);
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        try {
            connection.setRequestMethod(payload == null ? "GET" : "POST");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("OAI-Sites-Authorization", "Bearer " + gateway);
            if (payload != null) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(payload.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream out = connection.getOutputStream()) {
                    out.write(payload);
                }
            }
            int code = connection.getResponseCode();
            if (code == 401 || code == 403 || (code >= 300 && code < 400)) throw new Denied();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                byte[] block = new byte[16384];
                int count;
                while ((count = in.read(block)) != -1) buffer.write(block, 0, count);
                return buffer.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
