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
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public final class CounterWidget extends AppWidgetProvider {
    private static final int REFRESH = 420;
    private static final int PERIODIC = 421;

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        if (!new Credentials(context).connected()) {
            display(context, null, "Підключити");
            return;
        }
        display(context, null, "Оновлення…");
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        scheduler.schedule(job(context, REFRESH).build());
        schedule(context);
    }

    private static JobInfo.Builder job(Context context, int id) {
        return new JobInfo.Builder(id, new ComponentName(context, RefreshJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    }

    static void schedule(Context context) {
        ComponentName provider = new ComponentName(context, CounterWidget.class);
        if (AppWidgetManager.getInstance(context).getAppWidgetIds(provider).length == 0) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(PERIODIC) == null)
            scheduler.schedule(job(context, PERIODIC).setPeriodic(30 * 60 * 1000L).build());
    }

    @Override public void onDisabled(Context context) { cancel(context); }

    static void cancel(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        scheduler.cancel(REFRESH);
        scheduler.cancel(PERIODIC);
    }

    static void display(Context context, Client.Feed feed, String status) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget);
        views.setTextViewText(R.id.news, feed == null ? "—" : Integer.toString(feed.news.length()));
        views.setTextViewText(R.id.actions, feed == null ? "—" : Integer.toString(feed.pending));
        views.setTextViewText(R.id.status, feed == null ? status :
                LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
        Intent open = new Intent(context, MainActivity.class);
        views.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        AppWidgetManager.getInstance(context).updateAppWidget(
                new ComponentName(context, CounterWidget.class), views);
    }
}
