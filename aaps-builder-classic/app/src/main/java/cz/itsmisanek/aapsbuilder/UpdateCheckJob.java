package cz.itsmisanek.aapsbuilder;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks every 6 hours if nightscout/AndroidAPS has a new release.
 * For a new version it shows a notification, and when automatic build is on,
 * it starts the "AAPS Auto Update" workflow and lets {@link DownloadJob} fetch the APK.
 */
public class UpdateCheckJob extends JobService {
    private static final int JOB_ID = 1;
    private static final long PERIOD_MS = 6L * 60 * 60 * 1000;
    private static final String PREFS = "update_check";
    private static final String KEY_LAST = "last_seen_version";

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
        try {
            Gdh.check(context, true, false); // a new GlucoDataHandler release
        } catch (RuntimeException ignored) {
        }
        String latest = fetchLatestTag();
        if (latest == null) return false;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        String last = prefs.getString(KEY_LAST, null);
        if (latest.equals(last)) return true;
        prefs.edit().putString(KEY_LAST, latest).apply();
        // The first check only remembers the current version, so there is no notification
        // for a version that was already out when the app was installed.
        if (last == null) return true;

        Settings s = Settings.load(context);
        if (s.canAutoBuild() && startAutoBuild(s)) {
            DownloadJob.start(context, latest);
            Notify.show(context, Notify.ID_RELEASE, "Vyšla nová verze AAPS " + latest,
                    "Sestavení jsem spustil. Až bude hotové, stáhnu ho"
                            + (s.wifiOnly ? " přes Wi-Fi" : "") + " a dám ti vědět.", null);
        } else {
            Notify.show(context, Notify.ID_RELEASE, "Vyšla nová verze AAPS " + latest,
                    "Automatické sestavení ji do rána nahraje na Disk. Chceš ji hned? "
                            + "Otevři aplikaci a spusť sestavení.", null);
        }
        return true;
    }

    /**
     * Starts "AAPS Auto Update" for the newest version. It always builds fullRelease and
     * aapsclientRelease (they go to Google Drive), plus every type chosen for download here.
     */
    private static boolean startAutoBuild(Settings s) {
        List<String> types = new ArrayList<>();
        types.add(Settings.VARIANT_FULL);
        types.add(Settings.VARIANT_CLIENT);
        for (String v : s.variants) if (!types.contains(v)) types.add(v);
        return startBuild(s, types);
    }

    /** Asks "AAPS Auto Update" to build these types of the newest version (when they are not ready yet). */
    static boolean startBuild(Settings s, List<String> types) {
        String body = "{\"ref\":\"master\",\"inputs\":{\"variants\":\"" + TextUtils.join(",", types) + "\"}}";
        return GitHub.post("/repos/" + s.user + "/AndroidAPS/actions/workflows/aaps-auto-update.yml/dispatches",
                s.token, body);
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

    private static String fetchLatestTag() {
        String json = GitHub.get("/repos/nightscout/AndroidAPS/releases/latest", null);
        if (json == null) return null;
        Matcher m = Pattern.compile("\"tag_name\"\\s*:\\s*\"([0-9][0-9.]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }
}
