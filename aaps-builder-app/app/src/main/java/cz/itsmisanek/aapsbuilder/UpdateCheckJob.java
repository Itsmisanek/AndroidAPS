package cz.itsmisanek.aapsbuilder;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks every 6 hours if nightscout/AndroidAPS has a new release.
 * For a new version it shows a notification, and when automatic build is on,
 * it gets the update ready through {@link Updater} (the same path as the button).
 */
public class UpdateCheckJob extends JobService {
    private static final int JOB_ID = 1;
    private static final long PERIOD_MS = 6L * 60 * 60 * 1000;
    private static final String PREFS = "update_check";
    private static final String KEY_LAST = "last_seen_version";
    private static final String KEY_CHECKED = "last_check_ok_time";
    private static final String KEY_FAILED = "last_check_failed";

    /** Schedules the periodic check once. Calling it again does nothing. */
    public static void schedule(Context context) {
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null || js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, UpdateCheckJob.class))
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build());
    }

    /** Runs a check now in a background thread (used when the app opens). */
    public static void checkNow(Context context) {
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                check(app);
            } catch (RuntimeException ignored) {
            }
        }).start();
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean ok;
            try {
                ok = check(getApplicationContext());
            } catch (RuntimeException e) {
                ok = false;
            }
            jobFinished(params, !ok);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** Returns false when the check could not run (no network etc.). */
    static synchronized boolean check(Context context) {
        checkToken(context);
        try {
            SelfUpdate.check(context, true); // a new version of this app itself
        } catch (RuntimeException ignored) {
        }
        String latest = fetchLatestTag();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (latest == null) {
            // Remember the failure, so the app never calls itself "up to date" on old facts.
            prefs.edit().putBoolean(KEY_FAILED, true).apply();
            return false;
        }
        String last = prefs.getString(KEY_LAST, null);
        prefs.edit().putString(KEY_LAST, latest)
                .putLong(KEY_CHECKED, System.currentTimeMillis())
                .putBoolean(KEY_FAILED, false)
                .apply();
        Updater.reconcile(context, false);
        if (latest.equals(last)) return true;
        // The first check only remembers the current version, so there is no notification
        // for a version that was already out when the app was installed.
        if (last == null) return true;

        Settings s = Settings.load(context);
        boolean started = false;
        if (s.canAutoBuild()) {
            // Same path as the button: never starts a second build for the same version.
            String err = Updater.prepare(context, null, true);
            started = err.isEmpty();
        }
        if (started) {
            Notify.show(context, Notify.ID_RELEASE, "Vyšla nová verze AAPS " + latest,
                    "Připravuji aktualizaci. Až bude stažená, dám ti vědět"
                            + (s.wifiOnly ? " (stahuji jen přes Wi-Fi)" : "") + ".", null);
        } else {
            Notify.show(context, Notify.ID_RELEASE, "Vyšla nová verze AAPS " + latest,
                    "Otevři Auto AAPS a ťukni na „Připravit aktualizaci“.", null);
        }
        return true;
    }

    /**
     * Uses the token every check. This keeps GitHub from deleting it as unused (after one year),
     * and tells the user once when it stops working (expired or deleted).
     */
    private static void checkToken(Context context) {
        Settings s = Settings.load(context);
        if (s.token.isEmpty()) return;
        int code = GitHub.status("/user", s.token);
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (code == 401) {
            if (!prefs.getBoolean("token_bad", false)) {
                prefs.edit().putBoolean("token_bad", true).apply();
                Notify.show(context, Notify.ID_TOKEN, "Přístupový klíč GitHubu nefunguje",
                        "Asi vypršel nebo byl smazán. Vytvoř nový podle návodu v aplikaci a znovu se přihlas.", null);
            }
        } else if (code == 200) {
            prefs.edit().putBoolean("token_bad", false).apply();
        }
    }

    /** The newest AAPS version this app has seen, or "" before the first check. */
    static String lastSeen(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST, "");
    }

    /** Time of the last successful check, 0 when there was none yet. */
    static long lastCheckOk(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getLong(KEY_CHECKED, 0);
    }

    /** True when the last check could not reach GitHub. */
    static boolean lastCheckFailed(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_FAILED, false);
    }

    private static String fetchLatestTag() {
        String json = GitHub.get("/repos/nightscout/AndroidAPS/releases/latest", null);
        if (json == null) return null;
        Matcher m = Pattern.compile("\"tag_name\"\\s*:\\s*\"([0-9][0-9.]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }
}
