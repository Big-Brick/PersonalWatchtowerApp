package ua.bigbrick.watchtower;

import android.app.*;
import android.content.*;
import android.net.Uri;
import java.time.Instant;
import java.util.*;
import ua.bigbrick.watchtower.Catalog.Entry;

/** Rebuild the next local wake-up from the committed cache, including offline marks. */
public final class ReminderAlarms extends BroadcastReceiver {
    private static final String CHANNEL = "reminders";
    private static final int FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
    private static final long HOUR = 3600000L;

    static int horizon(Context c) { return c.getSharedPreferences("cache",0).getInt("hours",24); }
    static long time(String value) {
        try { return Instant.parse(value).toEpochMilli(); }
        catch (RuntimeException ignored) { return 0; }
    }

    private static PendingIntent timer(Context c) {
        return PendingIntent.getBroadcast(c,10,new Intent(c,ReminderAlarms.class),FLAGS);
    }

    static void clear(Context c) {
        c.getSystemService(AlarmManager.class).cancel(timer(c));
        c.getSystemService(NotificationManager.class).cancelAll();
        c.getSharedPreferences(CHANNEL,0).edit().clear().apply();
    }

    static void refresh(Context c, Catalog data, Client.Feed feed) {
        long now=System.currentTimeMillis(), window=horizon(c)*HOUR, wake=Long.MAX_VALUE;
        Set<String> total=new HashSet<>(), soon=new HashSet<>();
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        SharedPreferences prefs=c.getSharedPreferences(CHANNEL,0);
        SharedPreferences.Editor changes=prefs.edit();
        Set<String> expired=new HashSet<>(prefs.getAll().keySet());
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Нагадування",NotificationManager.IMPORTANCE_HIGH));
        for (Entry r:data.rows("reminders")) {
            Entry note=data.find("notes",r.get("note_id"));
            long due=time(r.get("next_at"));
            if (note==null || note.is("archived") || due==0) continue;
            if ("deadline".equals(r.get("kind"))) {
                total.add(note.key);
                if (due<=now+window) soon.add(note.key);
                else wake=Math.min(wake,due-window);
            }
            long notifyAt=Math.max(due,time(r.get("snoozed_until")));
            if (notifyAt>now) { wake=Math.min(wake,notifyAt); continue; }
            expired.remove(r.key);
            String signature=due+"-"+notifyAt;
            if (signature.equals(prefs.getString(r.key,"")) || !manager.areNotificationsEnabled()) continue;
            try {
                show(c,manager,r,note);
                changes.putString(r.key,signature);
            } catch (SecurityException ignored) { /* Permission may change during delivery. */ }
        }
        for (String key:expired) { manager.cancel(key,1); changes.remove(key); }
        changes.apply();
        feed.deadlines=total.size();
        feed.soon=soon.size();
        AlarmManager alarms=c.getSystemService(AlarmManager.class);
        if (wake==Long.MAX_VALUE) alarms.cancel(timer(c));
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,wake,timer(c));
    }

    private static void show(Context c, NotificationManager manager, Entry r, Entry note) {
        Uri uri=new Uri.Builder().scheme("watchtower").authority("reminder")
                .appendPath(r.key).appendPath(r.get("next_at")).build();
        Intent open=new Intent(c,MainActivity.class).setData(uri).putExtra("note",note.key);
        Intent delay=new Intent(open).putExtra("delay",r.key).putExtra("due",r.get("next_at"));
        Intent finish=new Intent(c,ReminderAlarms.class).setData(uri)
                .putExtra("finish",r.key).putExtra("due",r.get("next_at"));
        String when=("deadline".equals(r.get("kind"))?"До ":"На ")+Catalog.date(r.get("next_at"));
        manager.notify(r.key,1,new Notification.Builder(c,CHANNEL)
                .setSmallIcon(R.drawable.ic_tower).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentTitle(note.get("title")).setContentText(when+" · "+r.get("label"))
                .setContentIntent(PendingIntent.getActivity(c,11,open,FLAGS))
                .addAction(new Notification.Action.Builder(null,"Виконано",
                        PendingIntent.getBroadcast(c,12,finish,FLAGS)).build())
                .addAction(new Notification.Action.Builder(null,"Відкласти…",
                        PendingIntent.getActivity(c,13,delay,FLAGS)).build()).build());
    }

    @Override public void onReceive(Context context, Intent intent) {
        Context c=context.getApplicationContext();
        PendingResult work=goAsync();
        Client.IO.execute(()->{
            try {
                Credentials credentials=new Credentials(c);
                if (!credentials.connected()) return;
                Client client=new Client(c,credentials.read());
                Catalog data=new Catalog();
                Client.Feed feed=client.read(data,false);
                String key=intent.getStringExtra("finish");
                Entry r=key==null?null:data.find("reminders",key);
                Entry n=r==null?null:data.find("notes",r.get("note_id"));
                if (n!=null && !n.is("archived") && r.get("next_at").equals(intent.getStringExtra("due"))) {
                    client.mark("finish",r,System.currentTimeMillis());
                    CounterWidget.schedule(c);
                    feed=client.read(null,false);
                }
                if (feed!=null && credentials.connected()) CounterWidget.display(c,feed,"");
            } catch (Exception ignored) {
                if (new Credentials(c).connected()) CounterWidget.schedule(c);
            } finally { work.finish(); }
        });
    }
}
