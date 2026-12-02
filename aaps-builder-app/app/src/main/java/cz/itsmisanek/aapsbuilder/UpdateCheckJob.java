package cz.itsmisanek.aapsbuilder;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks about twice a day if nightscout/AndroidAPS has a new release.
 * When the version is new, it shows a notification.
 */
public class UpdateCheckJob extends JobService {
    private static final int JOB_ID = 1;
    private static final long PERIOD_MS = 6L * 60 * 60 * 1000; // every 6 hours
    private static final String CHANNEL_ID = "aaps_release";
    private static final String PREFS = "update_check";
    private static final String KEY_LAST = "last_seen_version";
    private static final String RELEASE_URL =
            "https://api.github.com/repos/nightscout/AndroidAPS/releases/latest";

    /** Schedules the periodic check once. Calling it again does nothing. */
    public static void schedule(Context context) {
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null || js.getPendingJob(JOB_ID) != null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, UpdateCheckJob.class))
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build();
        js.schedule(job);
    }

    /** Runs a check now in a background thread (used when the app opens). */
    public static void checkNow(Context context) {
        final Context app = context.getApplicationContext();
        new Thread(() -> check(app)).start();
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean ok = check(getApplicationContext());
            jobFinished(params, !ok);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** Returns false when the check could not run (no network etc.). */
    static boolean check(Context context) {
        String latest = fetchLatestTag();
        if (latest == null) return false;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        String last = prefs.getString(KEY_LAST, null);
        if (latest.equals(last)) return true;
        prefs.edit().putString(KEY_LAST, latest).apply();
        // The first check only remembers the current version, so there is no notification
        // for a version that was already out when the app was installed.
        if (last != null) notifyNewVersion(context, latest);
        return true;
    }

    static String lastSeen(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST, null);
    }

    private static String fetchLatestTag() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(RELEASE_URL).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "AAPS-Builder");
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                Matcher m = Pattern.compile("\"tag_name\"\\s*:\\s*\"([0-9][0-9.]*)\"")
                        .matcher(out.toString(StandardCharsets.UTF_8.name()));
                return m.find() ? m.group(1) : null;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void notifyNewVersion(Context context, String version) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "Nová verze AAPS", NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(context, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Vyšla nová verze AAPS " + version)
                .setContentText("Automatické sestavení ji do rána nahraje na Disk. Nebo ji sestav hned.")
                .setStyle(new Notification.BigTextStyle().bigText(
                        "Vyšla nová verze AAPS " + version + ". Automatické sestavení ji do rána "
                                + "nahraje na Google Disk. Chceš ji hned? Otevři aplikaci a spusť sestavení."))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        nm.notify(version.hashCode(), n);
    }
}
