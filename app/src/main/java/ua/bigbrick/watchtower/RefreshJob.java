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
        if (params.getJobId() == 421) {
            CounterWidget.cancel(this);
            CounterWidget.schedule(this);
            return false;
        }
        Credentials credentials = new Credentials(this);
        if (!credentials.connected()) return false;
        running.add(params);
        Client.IO.execute(() -> {
            try {
                Client.Feed feed = new Client(this, credentials.read()).read(null, true);
                finish(params, feed, "");
            } catch (Exception e) {
                finish(params, null, e instanceof Client.Denied ? "Перевір ключі" : "");
            }
        });
        return true;
    }

    private void finish(JobParameters params, Client.Feed feed, String message) {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (!running.remove(params)) return;
            if (new Credentials(this).connected() && (feed != null || !message.isEmpty())) CounterWidget.display(this, feed, message);
            jobFinished(params, feed == null && message.isEmpty() && new Credentials(this).connected());
        });
    }

    @Override public boolean onStopJob(JobParameters params) {
        running.remove(params);
        return new Credentials(this).connected();
    }
}
