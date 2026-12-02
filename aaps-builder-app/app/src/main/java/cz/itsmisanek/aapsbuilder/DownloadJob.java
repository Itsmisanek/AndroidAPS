package cz.itsmisanek.aapsbuilder;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

/**
 * Background job of {@link Updater}: waits for the GitHub build result of each chosen app,
 * downloads it over the allowed network and offers it for install. All state is saved,
 * so the job can be stopped at any time and goes on where it was.
 */
public class DownloadJob extends JobService {
    private volatile boolean stopped;

    @Override
    public boolean onStartJob(JobParameters params) {
        stopped = false;
        final Context c = getApplicationContext();
        new Thread(() -> {
            try {
                Updater.work(c, () -> stopped);
            } catch (RuntimeException ignored) {
            }
            if (!stopped) {
                jobFinished(params, false);
                Updater.scheduleWork(c);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stopped = true;
        // true: run again later; the download goes on from the saved part
        return true;
    }
}
