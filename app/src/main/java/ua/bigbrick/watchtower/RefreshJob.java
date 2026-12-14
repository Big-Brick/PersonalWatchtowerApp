package ua.bigbrick.watchtower;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;
import java.util.HashSet;
import java.util.Set;

public final class RefreshJob extends JobService {
    private final Set<JobParameters> running = new HashSet<>();

    @Override public boolean onStartJob(JobParameters params) {
        Credentials credentials = new Credentials(this);
        if (!credentials.connected()) return false;
        running.add(params);
        Client.IO.execute(() -> {
            try {
                Client.Feed feed = new Client(credentials.read()).read();
                finish(params, feed, "");
            } catch (Exception e) {
                finish(params, null, e instanceof Client.Denied ? "Перевір ключі" : "Немає даних");
            }
        });
        return true;
    }

    private void finish(JobParameters params, Client.Feed feed, String message) {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (!running.remove(params)) return;
            if (new Credentials(this).connected()) CounterWidget.display(this, feed, message);
            jobFinished(params, false);
        });
    }

    @Override public boolean onStopJob(JobParameters params) {
        running.remove(params);
        return false;
    }
}
