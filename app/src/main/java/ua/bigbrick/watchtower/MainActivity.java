package ua.bigbrick.watchtower;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class MainActivity extends Activity {
    private static final int DARK = 0xff102e37;
    private static final int GREEN = 0xff006b5d;
    private static final int MUTED = 0xff526671;
    private Credentials credentials;
    private LinearLayout root;
    private Client.Feed feed;
    private boolean detail;
    private boolean loading;
    private int scroll;
    private ScrollView page;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        credentials = new Credentials(this);
        root = column();
        root.setBackgroundColor(DARK);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        if (credentials.connected()) refresh(null);
        else connect("");
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (credentials.connected() && !loading) refresh(null);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(5), 0, dp(5));
        return view;
    }

    private Button button(String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextColor(GREEN);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private LinearLayout screen(String title, String actionTitle, Runnable action) {
        root.removeAllViews();
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(18), dp(8), dp(12), dp(8));
        bar.addView(label(title, 19, 0xffffffff, true), new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) {
            Button command = button(actionTitle, action);
            command.setTextColor(0xff75edcc);
            command.setBackgroundColor(DARK);
            bar.addView(command);
        }
        root.addView(bar);
        page = new ScrollView(this);
        page.setBackgroundColor(0xfff4f6f8);
        LinearLayout body = column();
        body.setPadding(dp(16), dp(14), dp(16), dp(24));
        page.addView(body);
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        return body;
    }

    private void connect(String error) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        detail = false;
        feed = null;
        LinearLayout body = screen("Personal Watchtower", null, null);
        body.addView(label("Підключити цей пристрій", 24, DARK, true));
        body.addView(label("На сайті введи назву пристрою, вибери «Тільки читання» та натисни «Видати ключі». Скопіюй увесь JSON у поле нижче.", 16, MUTED, false));
        body.addView(button("Відкрити пристрої на сайті", () ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Client.SITE + "/devices")))));
        EditText keys = new EditText(this);
        keys.setSaveEnabled(false);
        keys.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        keys.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keys.setHint("Ключі пристрою (JSON)");
        body.addView(keys);
        if (!error.isEmpty()) body.addView(label(error, 15, 0xff983f27, false));
        body.addView(button("Підключити", () -> refresh(keys.getText().toString().trim())));
    }

    private void refresh(String input) {
        if (loading) return;
        loading = true;
        detail = false;
        scroll = 0;
        feed = null;
        LinearLayout body = screen("Personal Watchtower", null, null);
        body.addView(new ProgressBar(this));
        body.addView(label("Завантажую новини…", 17, MUTED, false));
        Client.IO.execute(() -> {
            try {
                String access = input == null ? credentials.read() : input;
                Client.Feed result = new Client(access).read();
                if (input != null) credentials.save(access);
                runOnUiThread(() -> {
                    CounterWidget.schedule(this);
                    CounterWidget.display(this, result, "");
                    if (isDestroyed() || isFinishing()) return;
                    loading = false;
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    feed = result;
                    showList();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    loading = false;
                    String reason = e instanceof Client.Denied ? "Доступ відхилено. Перевір ключі пристрою."
                            : e instanceof JSONException ? "Перевір формат JSON із ключами."
                            : "Не вдалося отримати дані. Перевір з’єднання й повтори спробу.";
                    if (input != null) connect(reason);
                    else {
                        CounterWidget.display(this, null, "Немає даних");
                        LinearLayout retry = screen("Personal Watchtower", null, null);
                        retry.addView(label(reason, 17, DARK, false));
                        retry.addView(button("Повторити", () -> refresh(null)));
                        retry.addView(button("Від’єднати пристрій локально", this::disconnect));
                    }
                });
            }
        });
    }

    private void disconnect() {
        credentials.clear();
        CounterWidget.cancel(this);
        CounterWidget.display(this, null, "Підключити");
        connect("");
    }

    private String date(JSONObject item) {
        String value = item.optString("date");
        try {
            return DateTimeFormatter.ofPattern("dd.MM.yyyy  HH:mm")
                    .withZone(ZoneId.systemDefault()).format(Instant.parse(value));
        } catch (java.time.DateTimeException ignored) { return value; }
    }

    private void showList() {
        detail = false;
        LinearLayout body = screen("Personal Watchtower", "Оновити", () -> refresh(null));
        body.addView(label("Непрочитані · " + feed.news.length(), 23, DARK, true));
        if (feed.news.length() == 0) body.addView(label("Непрочитаних новин немає.", 16, MUTED, false));
        for (int i = 0; i < feed.news.length(); ++i) {
            JSONObject news = feed.news.optJSONObject(i);
            LinearLayout card = column();
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xffffffff);
            background.setCornerRadius(dp(14));
            card.setBackground(background);
            card.setPadding(dp(16), dp(10), dp(16), dp(12));
            card.addView(label(date(news), 13, GREEN, true));
            card.addView(label(news.optString("title"), 18, DARK, true));
            TextView excerpt = label(news.optString("content"), 15, MUTED, false);
            excerpt.setMaxLines(3);
            excerpt.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(excerpt);
            card.setOnClickListener(v -> showNews(news));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(12);
            body.addView(card, params);
        }
        body.addView(button("Від’єднати пристрій локально", this::disconnect));
        ScrollView list = page;
        list.post(() -> list.scrollTo(0, scroll));
    }

    private void showNews(JSONObject news) {
        scroll = page.getScrollY();
        detail = true;
        LinearLayout body = screen("Новина", "До списку", this::showList);
        body.addView(label(date(news), 14, GREEN, true));
        body.addView(label(news.optString("title"), 23, DARK, true));
        TextView text = label(news.optString("content"), 17, DARK, false);
        text.setLineSpacing(dp(4), 1);
        text.setTextIsSelectable(true);
        body.addView(text);
    }

    @Override public void onBackPressed() {
        if (detail) showList();
        else super.onBackPressed();
    }
}
