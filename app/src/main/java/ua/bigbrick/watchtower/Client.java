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
        File[] files = context.getNoBackupFilesDir().listFiles();
        if (files != null) for (File file : files)
            if (file.getName().startsWith("tower-")) file.delete();
    }

    static int retention(Context context) {
        return context.getSharedPreferences("cache",0).getInt("days",90);
    }

    static final class Denied extends IOException {}
    static final class Feed {
        final JSONArray news;
        final int pending;
        final long stamp, cursor;
        Feed(JSONObject result) throws JSONException {
            news = result.getJSONArray("unread");
            pending = result.getInt("pending");
            stamp = result.getLong("stamp");
            cursor = result.getLong("cursor");
        }
    }

    private native byte[] load(byte[] path, boolean sync, boolean catalog, int days, long now)
            throws IOException, JSONException;

    Feed read(Catalog target, boolean sync) throws Exception {
        catalog = target;
        try {
            byte[] data = load(path,sync,target != null,retention(context),System.currentTimeMillis());
            if (data == null) return null;
            Feed feed = new Feed(new JSONObject(new String(data, StandardCharsets.UTF_8)));
            if (target != null) target.index(feed.news);
            return feed;
        } finally {
            catalog = null;
        }
    }

    private void accept(byte[] page) throws JSONException {
        catalog.accept(new JSONObject(new String(page, StandardCharsets.UTF_8)));
    }

    private byte[] fetch(String request) throws IOException {
        URL url = new URL(SITE + "/api/client/v1/" + request);
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("OAI-Sites-Authorization", "Bearer " + gateway);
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
