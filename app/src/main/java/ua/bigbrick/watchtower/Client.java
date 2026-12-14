package ua.bigbrick.watchtower;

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

    Client(String credentials) throws JSONException {
        JSONObject data = new JSONObject(credentials);
        token = data.getString("token");
        gateway = data.getString("gateway_token");
        if (!token.matches("[a-f0-9-]{72}") || !gateway.matches("[!-~]+"))
            throw new JSONException("Invalid credentials");
    }

    static final class Denied extends IOException {}
    static final class Feed {
        final JSONArray news;
        final int pending;
        Feed(JSONObject result) throws JSONException {
            news = result.getJSONArray("unread");
            pending = result.getInt("pending");
        }
    }

    private native byte[] load() throws IOException;

    Feed readCatalog(Catalog target) throws Exception {
        catalog = target;
        Feed feed = read();
        target.index(feed.news);
        return feed;
    }

    Feed read() throws Exception {
        return new Feed(new JSONObject(new String(load(), StandardCharsets.UTF_8)));
    }

    // Called by the shared C++ reader once per page. Never forward credentials.
    private byte[] fetch(long cursor) throws IOException, JSONException {
        URL url = new URL(SITE + "/api/client/v1/sync?limit=40&cursor=" + cursor);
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
                byte[] page = buffer.toByteArray();
                if (catalog != null) catalog.accept(new JSONObject(new String(page, StandardCharsets.UTF_8)));
                return page;
            }
        } finally {
            connection.disconnect();
        }
    }
}
