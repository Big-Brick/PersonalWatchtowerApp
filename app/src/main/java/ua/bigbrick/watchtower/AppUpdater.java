package ua.bigbrick.watchtower;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.UUID;

/** The public release channel is separate from the Watchtower API and never receives credentials. */
final class AppUpdater {
    private static final String REPO = "https://github.com/Big-Brick/PersonalWatchtowerApp";
    private static final String API = "https://api.github.com/repos/Big-Brick/PersonalWatchtowerApp/releases/latest";
    private static final String ASSET = "PersonalWatchtower.apk";
    private static final int INSTALL_PERMISSION = 730;
    private static final long MAX_APK = 64L * 1024 * 1024;
    private final Activity activity;
    private boolean busy, closed, permissionPending;
    private ProgressDialog progress;

    private static final class Release {
        final long version, size;
        final String url;
        Release(long version, long size, String url) {
            this.version = version; this.size = size; this.url = url;
        }
    }

    AppUpdater(Activity activity, Bundle state) {
        this.activity = activity;
        permissionPending = state != null && state.getBoolean("update.permissionPending");
    }

    void save(Bundle state) { state.putBoolean("update.permissionPending", permissionPending); }

    void close() {
        closed = true;
        hideProgress();
    }

    private boolean alive() {
        return !closed && !activity.isFinishing() && !activity.isDestroyed();
    }

    void check(boolean manual) { check(manual, false); }

    private void check(boolean manual, boolean installAfterCheck) {
        if (busy || permissionPending) {
            if (manual) toast("Оновлення вже перевіряється або завантажується.");
            return;
        }
        if (!activity.getPackageName().equals("ua.bigbrick.watchtower.stable")) {
            if (manual) toast("Самооновлення доступне лише для стабільної версії.");
            return;
        }
        busy = true;
        if (manual) showProgress("Перевіряю оновлення…", false);
        new Thread(() -> {
            try {
                PackageInfo current = installed();
                Release release = latest();
                boolean newer = release.version > version(current);
                activity.runOnUiThread(() -> {
                    if (!alive()) return;
                    busy = false;
                    hideProgress();
                    if (!newer) {
                        if (manual) toast("Встановлено актуальну версію.");
                        return;
                    }
                    if (installAfterCheck) { download(release); return; }
                    new AlertDialog.Builder(activity)
                            .setTitle("Доступне оновлення")
                            .setMessage("Встановлена версія: " + current.versionName
                                    + "\nНова версія: 0.2." + release.version)
                            .setPositiveButton("Завантажити та встановити", (d, w) -> authorize(release))
                            .setNegativeButton("Пізніше", null).show();
                });
            } catch (Exception e) { failure(manual, "Не вдалося перевірити оновлення."); }
        }, "watchtower-update-check").start();
    }

    private void authorize(Release release) {
        if (busy || permissionPending) return;
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            download(release);
        } else {
            new AlertDialog.Builder(activity).setTitle("Дозвіл на встановлення")
                    .setMessage("Дозволь Android встановлювати оновлення з Personal Watchtower.")
                    .setPositiveButton("Відкрити налаштування", (d, w) -> {
                        try {
                            permissionPending = true;
                            activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName())), INSTALL_PERMISSION);
                        } catch (Exception e) {
                            permissionPending = false;
                            toast("Не вдалося відкрити налаштування дозволу.");
                        }
                    }).setNegativeButton("Скасувати", null).show();
        }
    }

    void onActivityResult(int request) {
        if (request != INSTALL_PERMISSION) return;
        permissionPending = false;
        if (activity.getPackageManager().canRequestPackageInstalls()) check(true, true);
        else toast("Для встановлення оновлення потрібен дозвіл.");
    }

    private void download(Release release) {
        if (busy) return;
        busy = true;
        showProgress("Завантажую оновлення…", true);
        new Thread(() -> {
            File apk = null;
            try {
                File folder = new File(activity.getCacheDir(), "updates");
                if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("cache");
                File[] old = folder.listFiles();
                if (old != null) for (File file : old)
                    if (file.lastModified() < System.currentTimeMillis() - 172800000L) file.delete();
                apk = new File(folder, UUID.randomUUID().toString() + ".apk");
                HttpURLConnection connection = connect(release.url, "application/octet-stream");
                try (InputStream input = connection.getInputStream();
                     OutputStream output = new FileOutputStream(apk)) {
                    byte[] buffer = new byte[32768];
                    long total = 0;
                    int n, last = -1;
                    while ((n = input.read(buffer)) != -1) {
                        total += n;
                        if (total > release.size) throw new IOException("size");
                        output.write(buffer, 0, n);
                        int percent = (int)(100 * total / release.size);
                        if (percent != last) {
                            last = percent;
                            activity.runOnUiThread(() -> {
                                if (alive() && progress != null) progress.setProgress(percent);
                            });
                        }
                    }
                    if (total != release.size) throw new IOException("incomplete");
                } finally { connection.disconnect(); }
                verify(apk, release);
                File verified = apk;
                activity.runOnUiThread(() -> {
                    if (!alive()) { verified.delete(); return; }
                    busy = false;
                    hideProgress();
                    try {
                        Uri uri = UpdateProvider.uri(activity, verified.getName());
                        Intent install = new Intent(Intent.ACTION_VIEW);
                        install.setDataAndType(uri, "application/vnd.android.package-archive");
                        install.setClipData(ClipData.newRawUri("APK", uri));
                        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        activity.startActivity(install);
                    } catch (Exception e) {
                        verified.delete();
                        toast("Не вдалося запустити системний інсталятор.");
                    }
                });
            } catch (Exception e) {
                if (apk != null) apk.delete();
                failure(true, "Не вдалося завантажити або перевірити APK. Оновлення не встановлено.");
            }
        }, "watchtower-update-download").start();
    }

    private static HttpURLConnection connect(String url, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", accept);
        c.setRequestProperty("User-Agent", "PersonalWatchtower-Android");
        try {
            if (c.getResponseCode() != 200 || !"https".equals(c.getURL().getProtocol()))
                throw new IOException("HTTP " + c.getResponseCode());
            return c;
        } catch (IOException e) { c.disconnect(); throw e; }
    }

    private static Release latest() throws Exception {
        HttpURLConnection c = connect(API, "application/vnd.github+json");
        JSONObject json;
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[8192];
            int n;
            while ((n = in.read(bytes)) != -1) {
                if (out.size() + n > 1024 * 1024) throw new IOException("metadata size");
                out.write(bytes, 0, n);
            }
            json = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
        } finally { c.disconnect(); }
        String tag = json.getString("tag_name");
        if (json.optBoolean("draft") || json.optBoolean("prerelease")
                || !tag.matches("android-[1-9][0-9]*")) throw new IOException("release");
        long code = Long.parseLong(tag.substring("android-".length()));
        JSONArray assets = json.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (!ASSET.equals(a.optString("name"))) continue;
            String expected = REPO + "/releases/download/" + tag + "/" + ASSET;
            long size = a.getLong("size");
            if (!expected.equals(a.getString("browser_download_url")) || size <= 0 || size > MAX_APK)
                throw new IOException("asset");
            return new Release(code, size, expected);
        }
        throw new IOException("missing APK");
    }

    private int signingFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
    }

    private PackageInfo installed() throws PackageManager.NameNotFoundException {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), signingFlags());
    }

    private static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static Signature[] signers(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28
                ? (info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners())
                : info.signatures;
    }

    private void verify(File apk, Release release) throws Exception {
        PackageInfo current = installed();
        PackageInfo candidate = activity.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), signingFlags());
        if (candidate == null || !current.packageName.equals(candidate.packageName)
                || version(candidate) != release.version || version(candidate) <= version(current))
            throw new IOException("package/version");
        Signature[] a = signers(current), b = signers(candidate);
        if (a == null || b == null || a.length == 0 || b.length == 0
                || !new HashSet<>(Arrays.asList(a)).equals(new HashSet<>(Arrays.asList(b))))
            throw new IOException("signing certificate");
    }

    private void failure(boolean notify, String message) {
        activity.runOnUiThread(() -> {
            if (!alive()) return;
            busy = false;
            hideProgress();
            if (notify) toast(message);
        });
    }

    private void showProgress(String message, boolean determinate) {
        progress = new ProgressDialog(activity);
        progress.setMessage(message);
        if (determinate) {
            progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
            progress.setMax(100);
        }
        progress.setCancelable(false);
        progress.show();
    }

    private void hideProgress() {
        if (progress != null) { progress.dismiss(); progress = null; }
    }

    private void toast(String message) {
        if (alive()) Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }
}
