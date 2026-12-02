package cz.itsmisanek.aapsbuilder;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;

import java.util.TimeZone;

/**
 * One local reminder at 19:00 for a ready update. Uses normal background jobs, so it needs
 * no exact alarm permission; Android may run it a bit later. One job id per app, so tapping
 * the button again replaces the reminder and never makes a second one.
 */
final class Reminder {
    private static final int JOB_BASE = 10;

    private Reminder() {
    }

    static int jobId(AppKind k) {
        return JOB_BASE + k.ordinal();
    }

    /** @return the time of the reminder, or 0 when it could not be planned */
    static long schedule(Context c, AppKind k) {
        long now = System.currentTimeMillis();
        long at = Evening.next(now, TimeZone.getDefault());
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return 0;
        PersistableBundle extras = new PersistableBundle();
        extras.putString(Notify.EXTRA_VARIANT, k.variant);
        try {
            js.schedule(new JobInfo.Builder(jobId(k), new ComponentName(c, ReminderJob.class))
                    .setMinimumLatency(at - now)
                    .setOverrideDeadline(at - now + 30L * 60 * 1000)
                    .setPersisted(true)
                    .setExtras(extras)
                    .build());
        } catch (RuntimeException e) {
            return 0;
        }
        return at;
    }

    static void cancel(Context c, AppKind k) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js != null) js.cancel(jobId(k));
    }
}
