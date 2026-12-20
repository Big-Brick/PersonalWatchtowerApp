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
import org.json.JSONArray;
import java.util.*;
import android.text.Editable;
import android.text.TextWatcher;
import ua.bigbrick.watchtower.Catalog.Entry;

public final class MainActivity extends Activity {
    static final int DARK = 0xff102e37;
    static final int GREEN = 0xff006b5d;
    static final int MUTED = 0xff526671;
    private Credentials credentials;
    private AppUpdater updater;
    private NewsMarkdown newsMarkdown;
    private LinearLayout root;
    Catalog catalog;
    private final Deque<Screen> history = new ArrayDeque<>();
    Screen current;
    static final class Screen {
        final String type;
        Entry item, parent;
        // Keep the opened body visible even if marking an old item as read
        // immediately makes it eligible for cache expiry.
        String openText = "";
        boolean rebind(Catalog data) {
            Entry detail = item == null ? null : data.find(item.type,item.key);
            Entry owner = parent == null ? null : data.find(parent.type,parent.key);
            if ((item != null && detail == null) || (parent != null && owner == null)) return false;
            if (detail != null && "news".equals(type) && !detail.is("_evicted"))
                openText = detail.get("content");
            item = detail;
            parent = owner;
            return true;
        }
        String query = "";
        final Set<String> tags = new HashSet<>();
        int origin;
        int filter, scroll, limit = 25;
        Screen(String type, Entry item, Entry parent) {
            this.type = type;
            this.item = item;
            if (item != null && "news".equals(type)) openText = item.get("content");
            this.parent = parent;
            if ((parent != null || type.equals("results")) && filters(type).length > 1) filter = filters(type).length - 1;
        }
    }
    private boolean loading;
    private ScrollView page;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        newsMarkdown = new NewsMarkdown(this);
        credentials = new Credentials(this);
        updater = new AppUpdater(this, state);
        root = column();
        root.setBackgroundColor(DARK);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        if (!credentials.connected()) connect("");
        if (state == null) updater.check(false);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        updater.save(state);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        updater.onActivityResult(request);
    }

    @Override protected void onDestroy() {
        updater.close();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (credentials.connected() && catalog != null && !openTarget()) select("news");
    }

    private final Notes notes = new Notes(this);
    private String afterSave;
    private boolean openTarget() {
        Intent i = getIntent();
        String key = afterSave != null ? afterSave : i.getStringExtra("note");
        if (key == null && !i.getBooleanExtra("deadlines",false)) return false;
        Entry note = key == null ? null : catalog.find("notes",key);
        if (key != null && note == null && loading) return false;
        afterSave = null;
        setIntent(new Intent(this,MainActivity.class));
        select("notes");
        if (key == null) { current.filter=2; render(); }
        if (note != null) {
            push(new Screen("notes",note,null));
            String delay = i.getStringExtra("delay");
            Entry r = delay==null ? null : catalog.find("reminders",delay);
            if (r!=null && r.get("note_id").equals(note.key) && r.get("next_at").equals(i.getStringExtra("due")))
                chooseSnooze(r);
        }
        return true;
    }

    boolean writeNote(JSONObject cmd, Runnable saved) {
        if (!connected() || loading) {
            notifyUser(loading ? "Дочекайся синхронізації." : "Для цієї зміни потрібен інтернет.");
            return false;
        }
        int id=session;
        loading=true;
        status("Зберігаю…");
        Client.IO.execute(()->{
            try {
                JSONObject response=new Client(this,credentials.read()).command(cmd);
                runOnUiThread(()->{
                    if (stale(id)) return;
                    loading=false;
                    if ("accepted".equals(response.optString("outcome","accepted"))) {
                        if ("save".equals(cmd.optString("op")) && !cmd.has("id")) afterSave=response.optString("id");
                        if (saved!=null) saved.run();
                    } else notifyUser("Запис уже змінився. Перевір оновлені дані.");
                    refresh(null);
                });
            } catch (Exception error) {
                runOnUiThread(()->{
                    if (stale(id)) return;
                    loading=false;
                    status(lastSync);
                    notifyUser("HTTP 409".equals(error.getMessage()) ? "Дані змінилися. Онови запис перед редагуванням."
                        : "Сайт не підтвердив зміну. Перевір дані та підключення.");
                });
            }
        });
        return true;
    }

    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(5), 0, dp(5));
        return view;
    }

    Button button(String title, Runnable action) {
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
        history.clear();
        catalog = null;
        LinearLayout body = screen("Personal Watchtower", null, null);
        body.addView(label("Підключити цей пристрій", 24, DARK, true));
        body.addView(label("На сайті введи назву пристрою та натисни «Видати ключі». Скопіюй увесь JSON у поле нижче.", 16, MUTED, false));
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
        updateButton(body);
    }

    private String message = "";
    private TextView indicator;
    private int session;
    private boolean foreground, online, retryOnConnect;
    private long shownCursor = -1;
    private boolean reloadLocal;
    private int shownDays = -1;
    private final android.net.ConnectivityManager.NetworkCallback network =
            new android.net.ConnectivityManager.NetworkCallback() {
        @Override public void onLost(android.net.Network n) {
            runOnUiThread(() -> {
                online = false;
                if (foreground && catalog != null) status("Офлайн · " + lastSync);
            });
        }
        @Override public void onCapabilitiesChanged(android.net.Network n, android.net.NetworkCapabilities caps) {
            boolean connected = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            runOnUiThread(() -> {
                if (foreground && connected && !online && credentials.connected()) {
                    if (loading) retryOnConnect = true;
                    else refresh(null);
                }
                online = connected;
            });
        }
    };

    boolean connected() {
        android.net.ConnectivityManager manager = getSystemService(android.net.ConnectivityManager.class);
        android.net.NetworkCapabilities caps = manager.getNetworkCapabilities(manager.getActiveNetwork());
        return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        online = connected();
        getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(network);
        if (credentials.connected()) refresh(null);
    }

    @Override protected void onStop() {
        foreground = false;
        getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(network);
        super.onStop();
    }

    private int queued;
    private String lastSync = "";
    private void status(String value) {
        message = queued > 0 ? value + " · У черзі " + queued : value;
        if (indicator != null) indicator.setText(message);
    }

    private boolean stale(int id) {
        return id != session || isDestroyed() || isFinishing();
    }

    private void show(Catalog snapshot, Client.Feed feed, boolean cached, int days) {
        boolean marksChanged = queued != feed.queued;
        queued = feed.queued;
        if (feed.conflicts > 0) notifyUser("Частину позначок пропущено через новіші зміни або видалення на сайті.");
        lastSync = "Синхронізовано " + Catalog.date(java.time.Instant.ofEpochMilli(feed.stamp).toString());
        status(cached ? "Кеш · " + lastSync : lastSync);
        CounterWidget.display(this, feed, "");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (catalog != null && catalog.boundary != 0 && !reloadLocal) {
            List<Entry> keep = new ArrayList<>();
            for (Entry e : catalog.rows("results")) {
                Entry index = snapshot.older.get(e.key);
                if (index != null && catalog.older.containsKey(e.key)
                        && index.get("_seq").equals(catalog.older.get(e.key).get("_seq"))) keep.add(e);
            }
            snapshot.addHistory(keep,catalog.boundary);
        }
        if (!reloadLocal && !marksChanged && catalog != null && shownCursor == feed.cursor && shownDays == days
                && catalog.older.keySet().equals(snapshot.older.keySet())
                && current != null && afterSave==null && !"notes".equals(current.type) && !"schedule".equals(current.type)) return;
        reloadLocal = false;
        shownCursor = feed.cursor;
        shownDays = days;
        catalog = snapshot;
        notes.permission();
        if (openTarget()) return;
        if (current == null) {
            select("news");
            return;
        }
        current.scroll = page.getScrollY();
        history.removeIf(screen -> !screen.rebind(snapshot));
        if (!current.rebind(snapshot)) select(current.type);
        else render();
    }

    private void refresh(String input) {
        if (loading) return;
        loading = true;
        int id = session;
        int days = Client.retention(this);
        boolean initial = input == null && (catalog == null || reloadLocal);
        if (catalog == null) {
            LinearLayout body = screen("Personal Watchtower", null, null);
            body.addView(new ProgressBar(this));
            body.addView(label("Завантажую дані…", 17, MUTED, false));
        } else status("Оновлення… · " + lastSync);
        Client.IO.execute(() -> {
            try {
                String access = input == null ? credentials.read() : input;
                Client client = new Client(this, access);
                if (initial) {
                    Catalog local = new Catalog();
                    Client.Feed stored = client.read(local,false);
                    if (stored != null) runOnUiThread(() -> {
                        if (!stale(id)) show(local,stored,true,-1);
                    });
                }
                if (!connected()) throw new java.net.UnknownHostException();
                Catalog snapshot = new Catalog();
                Client.Feed result = client.read(snapshot,true);
                if (input != null) credentials.save(access);
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    loading = retryOnConnect = false;
                    CounterWidget.cancel(this);
                    show(snapshot,result,false,days);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    loading = false;
                    boolean denied = e instanceof Client.Denied;
                    boolean offline = !connected();
                    String reason = denied ? "Доступ відхилено. Перевір ключі пристрою."
                            : input != null && e instanceof JSONException ? "Перевір формат JSON із ключами."
                            : offline ? "Немає мережі. Для першої синхронізації потрібен інтернет."
                            : "Не вдалося оновити дані. Повтори спробу.";
                    if (input != null) { connect(reason); return; }
                    if (offline || (!denied && queued > 0)) CounterWidget.schedule(this);
                    if (catalog != null) status((offline ? "Офлайн" : reason) + " · " + lastSync);
                    else {
                        LinearLayout retry = screen("Personal Watchtower", null, null);
                        retry.addView(label(reason, 17, DARK, false));
                        retry.addView(button("Повторити", () -> refresh(null)));
                        updateButton(retry);
                        retry.addView(button("Від’єднати пристрій локально", this::disconnect));
                    }
                    if (retryOnConnect && !offline && !denied && foreground) {
                        retryOnConnect = false;
                        refresh(null);
                    }
                });
            }
        });
    }

    private void chooseRetention() {
        if (loading) {
            Toast.makeText(this, "Дочекайся завершення синхронізації", Toast.LENGTH_SHORT).show();
            return;
        }
        int[] limits = {7,30,90,180,365,0};
        String[] names = {"7 днів","30 днів","90 днів","180 днів","365 днів","Без обмежень"};
        new android.app.AlertDialog.Builder(this)
            .setTitle("Зберігати тексти прочитаних новин")
            .setItems(names, (dialog, which) -> {
                getSharedPreferences("cache",0).edit().putInt("days",limits[which]).apply();
                shownDays = -1;
                render();
                refresh(null);
            }).show();
    }

    private void chooseCheckDays() {
        if (loading) { notifyUser("Дочекайся завершення синхронізації."); return; }
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setText(String.valueOf(Client.checkDays(this)));
        field.selectAll();
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Кеш перевірок у днях")
                .setMessage("Типово 30 днів. Старіші звіти можна переглянути онлайн.")
                .setView(field).setNegativeButton("Скасувати",null)
                .setPositiveButton("Зберегти",null).show();
        dialog.getButton(-1).setOnClickListener(v -> {
            int days;
            try { days = Integer.parseInt(field.getText().toString()); }
            catch (NumberFormatException ex) { days = 0; }
            if (days < 1 || days > 36500) { field.setError("Введи від 1 до 36 500 днів"); return; }
            getSharedPreferences("cache",0).edit().putInt("checkDays",days).apply();
            dialog.dismiss();
            reloadLocal = true;
            render();
            refresh(null);
        });
    }

    private void disconnect() {
        if (queued == 0 && savingReads.isEmpty() && !loading) { forgetDevice(); return; }
        new android.app.AlertDialog.Builder(this).setTitle("Від’єднати пристрій?")
                .setMessage("Локальний кеш і ненадіслані позначки буде видалено.")
                .setNegativeButton("Скасувати",null)
                .setPositiveButton("Від’єднати",(dialog,which) -> forgetDevice()).show();
    }

    private void forgetDevice() {
        queued = 0;
        savingReads.clear();
        current = null;
        session++;
        loading = retryOnConnect = false;
        credentials.clear();
        Client.IO.execute(() -> Client.clear(getApplicationContext()));
        CounterWidget.cancel(this);
        CounterWidget.display(this, null, "Підключити");
        connect("");
    }

    private void select(String type) {
        catalog.clearHistory();
        history.clear();
        current = new Screen(type, null, null);
        render();
    }

    void push(Screen next) {
        current.scroll = page.getScrollY();
        history.push(current);
        current = next;
        if ("news".equals(next.type) && next.item != null && !next.openText.isEmpty()
                && !next.item.is("_evicted")) markRead(next.item);
        render();
    }

    @Override public void onBackPressed() {
        if (history.isEmpty()) {
            if (catalog != null && !current.type.equals("news")) select("news");
            else super.onBackPressed();
        } else {
            current = history.pop();
            render();
        }
    }

    void render() {
        boolean nested = !history.isEmpty();
        LinearLayout body = screen(nested ? Catalog.sections.get(current.type) : "Personal Watchtower",
                nested ? "Назад" : "Оновити", nested ? this::onBackPressed : () -> refresh(null));
        indicator = label(message, 12, MUTED, false);
        body.addView(indicator);
        if (current.type.equals("notes")) notes.render(body);
        else if (current.item != null) detail(body, current.item);
        else if (current.type.equals("more")) menu(body);
        else if (current.type.equals("schedule")) schedule(body);
        else list(body);
        if (!nested) navigation();
        ScrollView shown = page;
        int y = current.scroll;
        shown.post(() -> shown.scrollTo(0, y));
    }

    private void navigation() {
        LinearLayout nav = new LinearLayout(this);
        for (String type : new String[]{"news","notes","lines","results","schedule","more"}) {
            String name = type.equals("schedule") ? "Розклад" : Catalog.sections.getOrDefault(type, "Ще");
            Button tab = button(name, () -> select(type));
            tab.setTextSize(12);
            tab.setSingleLine();
            tab.setAutoSizeTextTypeUniformWithConfiguration(8,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            tab.setMinWidth(0);
            tab.setMinimumWidth(0);
            tab.setPadding(0, dp(8), 0, dp(8));
            boolean active = current.type.equals(type) || (type.equals("more") &&
                    !Arrays.asList("news","notes","lines","results","schedule").contains(current.type));
            tab.setTextColor(active ? 0xff75edcc : 0xffdcebe9);
            tab.setBackgroundColor(active ? 0xff20484f : DARK);
            nav.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(nav);
    }

    private void schedule(LinearLayout body) {
        final String[] days = {"Понеділок","Вівторок","Середа","Четвер","П’ятниця","Субота","Неділя"};
        int today = java.time.LocalDate.now(Catalog.KYIV).getDayOfWeek().getValue();
        int count = 0;
        for (int d=1;d<=7;d++) count += catalog.group(String.valueOf(d)).length();
        int extra = catalog.group("monthly").length() + catalog.group("once").length()
                + catalog.group("other").length();
        body.addView(label("Розклад перевірок",23,DARK,true));
        body.addView(label("Плановий час за Києвом · Активні воркери",14,MUTED,false));

        LinearLayout tabs = new LinearLayout(this);
        String[] captions = {"Тиждень · " + count, "Інші · " + extra};
        for (int i=0;i<captions.length;i++) {
            final int index = i;
            Button tab = button(captions[i], () -> {
                current.filter = index;
                current.scroll = 0;
                render();
            });
            boolean active = current.filter == i;
            tab.setSelected(active);
            tab.setTextColor(active ? 0xffffffff : DARK);
            tab.setBackgroundColor(active ? GREEN : 0xffe3eeec);
            tabs.addView(tab,new LinearLayout.LayoutParams(0,-2,1));
        }
        body.addView(tabs);
        if (current.filter == 0) {
            for (int d=1;d<=7;d++)
                scheduleBlock(body,days[d-1],catalog.group(String.valueOf(d)),d==today);
        } else {
            if (extra == 0) body.addView(label("Інших перевірок не заплановано.",15,MUTED,false));
            String[] keys = {"monthly","once","other"};
            String[] titles = {"Щомісячні","Разові","Інші графіки"};
            for (int i=0;i<keys.length;i++) {
                JSONArray items = catalog.group(keys[i]);
                if (items.length()>0) scheduleBlock(body,titles[i],items,false);
            }
        }
    }

    private void scheduleBlock(LinearLayout body, String title, JSONArray items, boolean today) {
        LinearLayout block = column();
        GradientDrawable background = new GradientDrawable();
        background.setColor(today ? 0xffe9f8f3 : 0xffffffff);
        background.setCornerRadius(dp(14));
        if (today) background.setStroke(dp(1),GREEN);
        block.setBackground(background);
        block.setPadding(dp(14),dp(8),dp(14),dp(8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin = dp(14);
        body.addView(block,params);
        TextView heading = label(title + (today ? " · Сьогодні" : ""),18,today ? GREEN : DARK,true);
        block.addView(heading);
        if (items.length()==0) block.addView(label("Немає перевірок",14,MUTED,false));
        for (int i=0;i<items.length();i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            Entry worker = catalog.find("workers",item.optString("id"));
            if (worker == null) continue;
            Entry line = catalog.line(worker);
            View divider = new View(this);
            divider.setBackgroundColor(0xffdcebe9);
            block.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));

            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0,dp(6),0,dp(6));
            row.setMinimumHeight(dp(54));
            TextView time = label(item.optString("time","—"),16,GREEN,true);
            time.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
            time.setPadding(0,0,dp(14),0);
            row.addView(time,new LinearLayout.LayoutParams(-2,-2));
            LinearLayout description = column();
            String name = catalog.title(worker);
            StringJoiner meta = new StringJoiner(" · ");
            if (line != null && !catalog.title(line).equals(name)) meta.add(catalog.title(line));
            if (item.optBoolean("daily")) meta.add("Щодня");
            if (item.has("day")) meta.add(item.optInt("day") + "-го числа");
            if (item.has("date")) {
                String date = item.optString("date");
                try {
                    date = java.time.LocalDate.parse(date)
                            .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
                } catch (java.time.DateTimeException ignored) {}
                meta.add(date);
            }
            TextView nameView = label(name,15,DARK,true);
            nameView.setPadding(0,dp(2),0,dp(2));
            description.addView(nameView);
            if (meta.length()>0) description.addView(label(meta.toString(),13,MUTED,false));
            String due = worker.get("next_due_at");
            if (item.has("day") && !due.isEmpty())
                description.addView(label("За планом · " + Catalog.date(due),13,GREEN,false));
            if (!item.has("time")) description.addView(label("Графік не визначено",13,MUTED,false));
            row.addView(description,new LinearLayout.LayoutParams(0,-2,1));
            row.addView(label("›",22,MUTED,false),new LinearLayout.LayoutParams(-2,-2));
            row.setOnClickListener(v -> push(new Screen("workers",worker,null)));
            block.addView(row);
        }
    }

    private void menu(LinearLayout body) {
        int days = Client.retention(this);
        body.addView(button("Кеш новин · " + (days == 0 ? "без обмежень" : days + " днів"), this::chooseRetention));
        body.addView(button("Кеш перевірок · " + Client.checkDays(this) + " дн.", this::chooseCheckDays));
        body.addView(label("Термін для перевірок діє й на непрочитані звіти. Непрочитані новини та новини з активними нотатками зберігаються повністю.", 14, MUTED, false));
        notes.settings(body);
        for (String type : Catalog.sections.keySet()) {
            if (type.equals("instructions")) body.addView(label("Моніторинг", 21, DARK, true));
            if (type.equals("jobs")) body.addView(label("Система", 21, DARK, true));
            if (type.equals("tasks")) body.addView(label("Архів", 21, DARK, true));
            if (Arrays.asList("news","notes","lines","results").contains(type)) continue;
            Button link = button(Catalog.sections.get(type) + "  ·  " + catalog.rows(type).size(),
                    () -> push(new Screen(type, null, null)));
            link.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            body.addView(link);
        }
        updateButton(body);
        body.addView(button("Від’єднати пристрій локально", this::disconnect));
    }

    private void updateButton(LinearLayout body) {
        body.addView(button("Перевірити оновлення застосунку", () -> updater.check(true)));
    }

    private static String[] filters(String type) {
        switch (type) {
            case "news": case "results": return new String[]{"Непрочитані","Прочитані","Усі"};
            case "lines": return new String[]{"Активні","Архів","Усі"};
            case "workers": return new String[]{"Увімкнені","Вимкнені","Усі"};
            default: return new String[0];
        }
    }

    private boolean matches(Entry e) {
        int filter = current.filter;
        if (filter > 0 && filter == filters(e.type).length - 1) return true;
        switch (e.type) {
            case "news": return filter == 0 ? catalog.unread(e) : !e.get("read_at").isEmpty();
            case "results": return catalog.unread(e) == (filter == 0);
            case "lines": return e.is("archived") == (filter == 1);
            case "workers": return e.is("enabled") == (filter == 0);
            default: return true;
        }
    }

    private boolean belongs(Entry e, Entry parent) {
        if (parent == null) return true;
        switch (parent.type) {
            case "lines": return catalog.line(e) == parent;
            case "news": return parent.key.equals(e.get("news_id"));
            case "results": return parent.key.equals(e.get("result_id"));
            case "instructions": return parent.key.equals(e.get("instruction_id"));
            case "workers": return parent.key.equals(e.get("worker_id"));
            case "jobs": return parent.key.equals(e.get("job_id"));
            case "tasks": return parent.key.equals(e.get("task_id"));
            case "runs": return parent.key.equals(e.get("run_id"));
            default: return false;
        }
    }

    private void olderChecks() {
        if (loading) { notifyUser("Дочекайся завершення завантаження."); return; }
        final long day = 86_400_000L;
        long end = catalog.boundary == 0 ? System.currentTimeMillis() - Client.checkDays(this)*day
                                         : catalog.boundary;
        long from = end - 30*day;
        List<String> ids = new ArrayList<>();
        for (Entry e : catalog.older.values()) {
            long started = Catalog.started(e);
            if (catalog.find("results",e.key)==null && (started >= from || started == Long.MIN_VALUE))
                ids.add(e.key);
        }
        if (ids.isEmpty()) {
            catalog.boundary = from;
            notifyUser("За попередні 30 днів перевірок немає.");
            render();
            return;
        }
        Screen screen = current;
        int id = session;
        loading = true;
        status("Завантажую старіші перевірки…");
        Client.IO.execute(() -> {
            try {
                List<Entry> checks = new Client(this,credentials.read()).history(ids);
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    loading = false;
                    status(lastSync);
                    if (current != screen) return;
                    catalog.addHistory(checks,from);
                    current.scroll = page.getScrollY();
                    current.limit += 25;
                    render();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    loading = false;
                    status(lastSync);
                    notifyUser("Не вдалося завантажити історію. Перевір з’єднання й онови список.");
                });
            }
        });
    }

    private void list(LinearLayout body) {
        String type = current.type;
        if (current.parent != null) body.addView(label(catalog.title(current.parent), 16, GREEN, true));
        TextView heading = label("", 23, DARK, true);
        body.addView(heading);
        String[] options = filters(type);
        if (options.length > 0) {
            HorizontalScrollView strip = new HorizontalScrollView(this);
            LinearLayout row = new LinearLayout(this);
            for (int i=0; i<options.length; i++) {
                int index = i;
                Button option = button(options[i], () -> {
                    current.filter = index;
                    current.scroll = 0;
                    current.limit = 25;
                    render();
                });
                option.setBackgroundColor(i == current.filter ? GREEN : 0xffe3eeec);
                option.setTextColor(i == current.filter ? 0xffffffff : DARK);
                row.addView(option);
            }
            strip.addView(row);
            body.addView(strip);
            View selected = row.getChildAt(current.filter);
            strip.post(() -> strip.scrollTo(selected.getLeft(), 0));
        }
        EditText search = new EditText(this);
        search.setSingleLine();
        search.setHint("Пошук у списку");
        search.setText(current.query);
        body.addView(search);
        LinearLayout cards = column();
        body.addView(cards);
        List<Entry> entries = new ArrayList<>();
        for (Entry e : catalog.rows(type))
            if (belongs(e, current.parent) && matches(e)) entries.add(e);
        if (type.equals("results")) entries.sort(Comparator.comparingLong(Catalog::started).reversed()
                .thenComparing(e -> e.key));
        else entries.sort(Comparator.comparing(catalog::time).reversed());
        Runnable redraw = () -> {
            cards.removeAllViews();
            int count = 0;
            String query = current.query.trim().toLowerCase(Locale.ROOT);
            for (Entry e : entries) {
                if (!query.isEmpty() && !catalog.title(e).toLowerCase(Locale.ROOT).contains(query)
                        && !e.data.toString().toLowerCase(Locale.ROOT).contains(query)) continue;
                if (++count <= current.limit) card(cards, e);
            }
            heading.setText(Catalog.sections.get(type) + " · " + count);
            if (count == 0) cards.addView(label("Немає записів за цими умовами.", 16, MUTED, false));
            if (count > current.limit) cards.addView(button("Показати ще", () -> {
                current.limit += 25;
                current.scroll = page.getScrollY();
                render();
            }));
            else if (type.equals("results") && current.parent == null
                    && catalog.hasOlder()) {
                cards.addView(button("Завантажити попередні 30 днів", this::olderChecks));
            }
        };
        redraw.run();
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                current.query = s.toString();
                current.limit = 25;
                redraw.run();
            }
        });
    }

    private void newsPreview(LinearLayout card, Entry entry) {
        String text = entry.get("content");
        if (entry.is("_evicted") || text.isEmpty()) {
            card.addView(label(entry.is("_evicted") ? "Текст поза кешем" : "Без тексту", 13, MUTED, false));
        } else {
            TextView excerpt = label("", 15, MUTED, false);
            excerpt.setLinkTextColor(GREEN);
            boolean capped = newsMarkdown.preview(excerpt, text);
            excerpt.setMaxLines(3);
            excerpt.setEllipsize(TextUtils.TruncateAt.END);
            TextView hint = label("", 13, MUTED, true);
            excerpt.addOnLayoutChangeListener((view,l,t,r,b,oldL,oldT,oldR,oldB) -> {
                android.text.Layout layout = excerpt.getLayout();
                if (layout == null || layout.getLineCount() == 0) return;
                int last = Math.min(layout.getLineCount(),excerpt.getMaxLines()) - 1;
                boolean clipped = capped || layout.getLineCount() > excerpt.getMaxLines()
                        || layout.getEllipsisCount(last) > 0 || layout.getLineEnd(last) < excerpt.length();
                String caption = clipped ? "Уривок · Читати далі →" : "Повний текст";
                if (!TextUtils.equals(caption,hint.getText())) {
                    hint.setTextColor(clipped ? GREEN : MUTED);
                    hint.setText(caption);
                }
            });
            card.addView(excerpt);
            card.addView(hint);
        }
        if (entry.get("read_at").isEmpty()) {
            Button mark = button("Позначити прочитаною", () -> markRead(entry));
            mark.setContentDescription("Позначити прочитаною · " + catalog.title(entry));
            mark.setEnabled(!savingReads.contains(entry.key));
            mark.setTextSize(14);
            mark.setMinHeight(dp(48));
            mark.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffe3f4ee));
            card.addView(mark, new LinearLayout.LayoutParams(-1,-2));
        }
    }

    void card(LinearLayout parent, Entry e) {
        LinearLayout card = column();
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xffffffff);
        background.setCornerRadius(dp(14));
        card.setBackground(background);
        card.setPadding(dp(16), dp(10), dp(16), dp(12));
        StringJoiner meta = new StringJoiner("  ·  ");
        Entry line = catalog.line(e);
        if (line != null && line != e) meta.add(catalog.title(line));
        if (!catalog.status(e).isEmpty()) meta.add(catalog.status(e));
        if (e.is("_queued")) meta.add("У черзі");
        if (!catalog.time(e).isEmpty()) meta.add(Catalog.date(catalog.time(e)));
        if (meta.length() > 0) card.addView(label(meta.toString(), 13, GREEN, true));
        TextView title = label(catalog.title(e), 18, DARK, true);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title);
        if ("news".equals(e.type)) newsPreview(card,e);
        else {
            String preview = catalog.summary(e);
            if (!preview.isEmpty()) {
                TextView excerpt = label(preview.substring(0, Math.min(350, preview.length())), 15, MUTED, false);
                excerpt.setMaxLines(3);
                excerpt.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(excerpt);
            }
        }
        card.setOnClickListener(v -> push(new Screen(e.type, e, null)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(12);
        parent.addView(card, params);
    }

    void field(LinearLayout body, String caption, String value) {
        field(body, caption, value, null);
    }

    private void field(LinearLayout body, String caption, String value, String newsField) {
        boolean markdown = newsField != null;
        if (value.isEmpty()) return;
        TextView name = label(caption, 14, GREEN, true);
        name.setPadding(0, dp(16), 0, 0);
        body.addView(name);
        TextView text = label(markdown ? "" : value, 16, DARK, false);
        text.setLineSpacing(dp(3), 1);
        if (markdown) {
            text.setLinkTextColor(GREEN);
            newsMarkdown.article(text, value);
        } else if (value.startsWith("https://") || value.startsWith("http://")) {
            android.text.util.Linkify.addLinks(text, android.text.util.Linkify.WEB_URLS);
            text.setLinkTextColor(GREEN);
        }
        if (!markdown) text.setTextIsSelectable(true);
        if ("content".equals(newsField)) notes.selection(text,current.item);
        body.addView(text);
    }

    private void related(LinearLayout body, Entry parent, String... types) {
        for (String type : types) {
            int count = 0;
            for (Entry row : catalog.rows(type)) if (belongs(row, parent)) count++;
            if (count > 0) body.addView(button(Catalog.sections.get(type) + " · " + count,
                    () -> push(new Screen(type, null, parent))));
        }
    }

    private void link(LinearLayout body, Entry entry) {
        if (entry == null) return;
        body.addView(button(Catalog.sections.get(entry.type) + " · " + catalog.title(entry),
                () -> push(new Screen(entry.type, entry, null))));
    }

    private boolean report(LinearLayout body, String value, String summary) {
        JSONObject data;
        try { data = new JSONObject(value); }
        catch (JSONException ignored) { return false; }
        if (!data.has("summary") && !data.has("report") && !data.has("checked")) return false;
        String brief = data.optString("summary", "");
        if (!brief.equals(summary)) field(body, "Підсумок звіту", brief);
        field(body, "Повний звіт", data.optString("report", ""));
        String[][] sections = {
            {"checked","Що перевірено"}, {"confirmed","Підтверджено"},
            {"unconfirmed","Не підтверджено"}, {"unresolved","Відкриті питання"}
        };
        for (String[] section : sections) {
            JSONArray items = data.optJSONArray(section[0]);
            if (items == null) continue;
            StringJoiner lines = new StringJoiner("\n\n");
            for (int i=0; i<items.length(); i++) lines.add("•  " + items.optString(i));
            field(body, section[1], lines.toString());
        }
        String outcome = data.optString("outcome", "");
        switch (outcome) {
            case "new_information": outcome = "Знайдено нову інформацію"; break;
            case "no_new_information": outcome = "Нових відомостей не знайдено"; break;
            case "no_confirmation": outcome = "Підтвердження не знайдено"; break;
            case "disproved": outcome = "Твердження спростовано"; break;
            case "incomplete": outcome = "Дослідження неповне"; break;
        }
        field(body, "Результат", outcome);
        JSONArray sources = data.optJSONArray("sources_examined");
        if (sources != null) {
            for (int i=0; i<sources.length(); i++) {
                JSONObject source = sources.optJSONObject(i);
                if (source != null) field(body, source.optString("title","Джерело"), source.optString("url"));
                else field(body, "Джерело", sources.optString(i));
            }
        }
        return true;
    }

    void notifyUser(String text) {
        Toast.makeText(this,text,Toast.LENGTH_LONG).show();
    }

    private final Set<String> savingReads = new HashSet<>();

    private void markRead(Entry entry) {
        if (entry.get("read_at").isEmpty() && savingReads.add(entry.key))
            change(entry,"read",0,shownCursor);
    }

    void change(Entry entry, String kind, long until, long cursor) {
        // Reads can arrive while cached news is visible during sync. Client.IO
        // serializes them after the refresh and preserves the original tap time.
        boolean read = kind.equals("read");
        if (loading && !read) {
            notifyUser("Триває синхронізація. Спробуй ще раз за мить.");
            return;
        }
        boolean snooze = kind.equals("snooze");
        long at = System.currentTimeMillis();
        if (snooze && (!connected() || until <= at)) {
            notifyUser(until <= at ? "Вибери час у майбутньому." : "Для відкладання потрібен інтернет.");
            return;
        }
        if (snooze) {
            writeNote(Notes.json("op","delay","id",entry.key,"due",entry.get("next_at"),"until",Client.iso(until)),null);
            return;
        }
        int id = session;
        if (!read) loading = true;
        status(snooze ? "Відкладаю дію…" : "Зберігаю позначку…");
        Client.IO.execute(() -> {
            try {
                Client client = new Client(this,credentials.read());
                client.mark(kind,entry,at);
                Catalog local = new Catalog();
                Client.Feed feed = client.read(local,false);
                runOnUiThread(() -> {
                    if (id != session) return;
                    if (isDestroyed() || isFinishing()) {
                        CounterWidget.schedule(this);
                        return;
                    }
                    if (read) savingReads.remove(entry.key);
                    else loading = false;
                    show(local,feed,true,-1);
                    if (connected()) {
                        if (savingReads.isEmpty()) refresh(null);
                    } else {
                        status("Офлайн · " + lastSync);
                        CounterWidget.schedule(this);
                    }
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    if (read) {
                        savingReads.remove(entry.key);
                        render();
                    } else loading = false;
                    notifyUser(snooze ? "Сайт не підтвердив відкладання. Перевір стан дії."
                            : "Не вдалося зберегти позначку. Перевір стан запису.");
                    refresh(null);
                });
            }
        });
    }

    void chooseSnooze(Entry entry) {
        if (!connected()) {
            notifyUser("Для відкладання потрібен інтернет.");
            return;
        }
        long cursor = shownCursor;
        java.time.ZoneId zone = Catalog.KYIV;
        String[] options = {"На годину", "На 3 години", "До завтра, 09:00", "Вибрати дату й час…"};
        new android.app.AlertDialog.Builder(this).setTitle("Відкласти нагадування · час Києва")
            .setItems(options, (dialog, which) -> {
                java.time.ZonedDateTime now = java.time.ZonedDateTime.now(zone);
                if (which < 3) {
                    java.time.ZonedDateTime target = which == 2
                            ? now.toLocalDate().plusDays(1).atTime(9,0).atZone(zone)
                            : now.plusHours(which == 0 ? 1 : 3);
                    change(entry,"snooze",target.toInstant().toEpochMilli(),cursor);
                    return;
                }
                android.app.DatePickerDialog date = new android.app.DatePickerDialog(this,
                    (view,y,m,d) -> {
                        android.app.TimePickerDialog time = new android.app.TimePickerDialog(this,
                            (picker,h,min) -> change(entry,"snooze",
                                    java.time.LocalDateTime.of(y,m+1,d,h,min).atZone(zone).toInstant().toEpochMilli(),cursor),
                            now.plusHours(1).getHour(),now.getMinute(),true);
                        time.setTitle("Час за Києвом");
                        time.show();
                    },now.getYear(),now.getMonthValue()-1,now.getDayOfMonth());
                date.show();
            }).show();
    }

    boolean scheduleCommand(JSONObject command, java.util.function.Consumer<JSONObject> success) {
        if (!connected() || loading) {
            notifyUser(loading ? "Дочекайся синхронізації." : "Для зміни графіка потрібен інтернет.");
            return false;
        }
        int id = session;
        loading = true;
        status("Перевіряю графік…");
        Client.IO.execute(() -> {
            try {
                JSONObject result = new Client(this,credentials.read()).schedule(command);
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    loading = false;
                    status(lastSync);
                    success.accept(result);
                    if ("apply".equals(command.optString("op"))) refresh(null);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (stale(id)) return;
                    loading = false;
                    status(lastSync);
                    String message = error.getMessage();
                    notifyUser("HTTP 409".equals(message)
                            ? "Графік змінився або перевірка виконується. Онови дані й повтори."
                            : "HTTP 422".equals(message) ? "Некоректний графік або дата в минулому."
                            : "Сайт не підтвердив операцію. Перевір графік після синхронізації.");
                    refresh(null);
                });
            }
        });
        return true;
    }

    private void controls(LinearLayout body, Entry e) {
        if (e.is("_queued")) {
            body.addView(label("Позначку збережено на пристрої. Очікує синхронізації.", 14, GREEN, false));
            body.addView(button("Синхронізувати", () -> refresh(null)));
        } else if ("news".equals(e.type) && e.get("read_at").isEmpty()) {
            if (savingReads.contains(e.key)) body.addView(label("Зберігаю позначку…",14,GREEN,false));
            else body.addView(button("Позначити прочитаною", () -> markRead(e)));

        }
    }

    private void detail(LinearLayout body, Entry e) {
        if (!catalog.status(e).isEmpty()) body.addView(label(catalog.status(e), 14, GREEN, true));
        body.addView(label(catalog.title(e), 23, DARK, true));
        if (!catalog.time(e).isEmpty()) body.addView(label(Catalog.date(catalog.time(e)), 14, MUTED, false));
        controls(body,e);
        if (e.is("_evicted") && current.openText.isEmpty()) {
            body.addView(label("Текст поза терміном зберігання. Збільш термін у налаштуваннях кешу, щоб завантажити його знову.", 15, MUTED, false));
            body.addView(button("Змінити термін зберігання", this::chooseRetention));
        }
        if (e.type.equals("workers")) {
            field(body, "Графік", Catalog.schedule(e));
            Entry line = catalog.line(e);
            if (line != null && !line.is("archived"))
                body.addView(button("Редагувати графік", () -> new ScheduleEditor(this,e).show()));
        }
        if (e.type.equals("results")) {
            Entry read = catalog.find("result_reads", e.key);
            if (read != null) field(body, "Прочитано", Catalog.date(read.get("read_at")));
        }
        String[][] fields = {
            {"deadline","Термін виконання"},
            {"base_criticality","Базова критичність"}, {"next_due_at","Наступна перевірка"},
            {"last_started_at","Останній запуск"}, {"scheduled_for","Заплановано на"},
            {"finished_at","Завершено"}, {"event_date","Дата події"}, {"read_at","Прочитано"},
            {"summary","Підсумок"}, {"description","Опис"}, {"content","Текст"},
            {"context_notes","Контекст"}, {"url","Посилання"}, {"value","Значення"},
            {"additional","Додаткові вказівки"}, {"report","Звіт"}, {"error","Помилка"},
            {"last_error","Остання помилка"}, {"config","Конфігурація"}, {"before_json","До зміни"},
            {"run_status","Стан запуску"}, {"lease_until","Резервування до"},
            {"prompt_text","Промпт"}, {"snapshot","Знімок перевірки"},
            {"raw_request_body","Запит"}, {"raw_response_body","Відповідь"}
        };
        for (String[] pair : fields) {
            String value = "news".equals(e.type) && "content".equals(pair[0])
                    ? current.openText : e.get(pair[0]);
            if (value.isEmpty()) continue;
            if ("news".equals(e.type) && ("content".equals(pair[0]) || "summary".equals(pair[0]))) {
                field(body, pair[1], value, pair[0]);
                continue;
            }
            if (pair[0].equals("report") && report(body, value, e.get("summary"))) continue;
            if (value.startsWith("{") || value.startsWith("[")) {
                try {
                    Object json = new org.json.JSONTokener(value).nextValue();
                    if (json instanceof org.json.JSONObject)
                        value = ((org.json.JSONObject) json).toString(2);
                    if (json instanceof org.json.JSONArray)
                        value = ((org.json.JSONArray) json).toString(2);
                } catch (JSONException ignored) {}
            } else if (value.contains("T") && value.endsWith("Z")) value = Catalog.date(value);
            field(body, pair[1], value);
        }
        if (!e.type.equals("lines")) link(body, catalog.line(e));
        link(body, catalog.find("news", e.get("news_id")));
        link(body, catalog.find("instructions", e.get("instruction_id")));
        link(body, catalog.find("workers", e.get("worker_id")));
        link(body, catalog.find("results", e.get("result_id")));
        link(body, catalog.find("jobs", e.get("job_id")));
        link(body, catalog.find("tasks", e.get("task_id")));
        link(body, catalog.find("runs", e.get("run_id")));
        switch (e.type) {
            case "lines": related(body,e,"instructions","workers","results","news","facts","links","jobs"); break;
            case "news": notes.news(body,e); related(body,e,"facts","links"); break;
            case "instructions": related(body,e,"workers","results","instruction_versions","jobs"); break;
            case "workers": notes.policy(body,e); related(body,e,"results","jobs","dispatches","worker_automations"); break;
            case "results": related(body,e,"news","invocations"); link(body,catalog.find("executions",e.key)); break;
            case "jobs": related(body,e,"executions","dispatches"); break;
            case "tasks": related(body,e,"runs"); break;
            case "runs": related(body,e,"sources"); break;
        }
        Button raw = new Button(this);
        raw.setText("Усі поля запису");
        raw.setTextColor(GREEN);
        raw.setOnClickListener(v -> {
            v.setVisibility(View.GONE);
            try { field(body, "Дані API", e.data.toString(2)); }
            catch (JSONException ignored) { field(body, "Дані API", e.data.toString()); }
        });
        body.addView(raw);
    }
}
