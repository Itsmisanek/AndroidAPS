package cz.itsmisanek.aapsbuilder;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

/** At 19:00: shows the ready update again, but only when it is still needed and the file is there. */
public class ReminderJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        AppKind k = AppKind.ofVariant(params.getExtras().getString(Notify.EXTRA_VARIANT, ""));
        if (k == null) return false;
        final Context c = getApplicationContext();
        new Thread(() -> {
            try {
                // reconcile drops the work when the app was installed or the file is gone
                Updater.reconcile(c, true);
                Pending p = Updater.load(c, k);
                if (p.phase == Phase.READY && Updater.apkFile(c, k).isFile()) Notify.ready(c, k, p);
            } catch (RuntimeException ignored) {
            }
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
