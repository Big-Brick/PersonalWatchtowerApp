package ua.bigbrick.watchtower;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class CounterWidget extends AppWidgetProvider {
    private static final int REFRESH = 420;
    private static final int PERIODIC = 421;

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        if (!new Credentials(context).connected()) {
            display(context, null, "Підключити");
            return;
        }
        cancel(context);
        PendingResult pending = goAsync();
        Client.IO.execute(() -> {
            try {
                Credentials credentials = new Credentials(context);
                Client.Feed cached = new Client(context, credentials.read()).read(null, false);
                if (credentials.connected()) {
                    display(context, cached, "Оновлення…");
                    schedule(context);
                }
            } catch (Exception ignored) {
                if (new Credentials(context).connected()) schedule(context);
            } finally {
                pending.finish();
            }
        });
    }

    static void schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        scheduler.cancel(PERIODIC);
        if (scheduler.getPendingJob(REFRESH) == null)
            scheduler.schedule(new JobInfo.Builder(REFRESH, new ComponentName(context, RefreshJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
    }

    @Override public void onDisabled(Context context) {
        // The one-shot job may also be delivering offline changes for the app.
        context.getSystemService(JobScheduler.class).cancel(PERIODIC);
    }

    static void cancel(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        scheduler.cancel(REFRESH);
        scheduler.cancel(PERIODIC);
    }

    static void display(Context context, Client.Feed feed, String status) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget);
        views.setTextViewText(R.id.news, feed == null ? "—" : Integer.toString(feed.news.length()));
        views.setTextViewText(R.id.deadlines, feed == null ? "—" : feed.soon + "/" + feed.deadlines);
        views.setTextViewText(R.id.status, feed == null ? status :
                Instant.ofEpochMilli(feed.stamp).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("dd.MM HH:mm")));
        Intent open = new Intent(context, MainActivity.class);
        views.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Intent deadlines = new Intent(context, MainActivity.class).putExtra("deadlines",true);
        views.setOnClickPendingIntent(R.id.deadline_panel, PendingIntent.getActivity(context,1,deadlines,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        AppWidgetManager.getInstance(context).updateAppWidget(
                new ComponentName(context, CounterWidget.class), views);
    }
}
