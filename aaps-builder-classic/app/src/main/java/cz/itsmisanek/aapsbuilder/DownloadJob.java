package cz.itsmisanek.aapsbuilder;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Waits for the APK of a new AAPS version on GitHub (artifact "aaps-TAG-VARIANT"),
 * downloads it over the allowed network and shows a notification to install it.
 */
public class DownloadJob extends JobService {
    private static final int JOB_ID = 2;
    private static final long RETRY_MS = 10L * 60 * 1000;
    private static final long GIVE_UP_MS = 4L * 60 * 60 * 1000;
    private static final String PREFS = "download";

    /** Starts waiting for the given version: all types chosen in Nastavení. */
    static void start(Context context, String tag) {
        start(context, tag, null);
    }

    /** Starts waiting for the given version. With "only", just these of the chosen types (and their watch APKs). */
    static void start(Context context, String tag, Set<String> only) {
        SharedPreferences.Editor e = context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear()
                .putString("tag", tag).putLong("since", System.currentTimeMillis());
        if (only != null) e.putStringSet("only", only);
        e.commit();
        DlState.forget(context, "aaps:");
        schedule(context, RETRY_MS);
    }

    /**
     * Like start(context, tag, only), but when the app already waits for this version, the new
     * types are added to the wait (each type has its own "Stáhnout" button in Přehled).
     */
    static void add(Context context, String tag, Set<String> only) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        Set<String> old = prefs.getStringSet("only", null);
        if (!tag.equals(prefs.getString("tag", null)) || old == null) {
            start(context, tag, only);
            return;
        }
        Set<String> all = new HashSet<>(old);
        all.addAll(only);
        prefs.edit().putStringSet("only", all).putLong("since", System.currentTimeMillis()).commit();
        for (String v : only) if (!DlState.running("aaps:" + v)) DlState.done(context, "aaps:" + v);
        ensureScheduled(context);
    }

    /** Makes sure the background job exists while a download waits (e.g. after the app was killed mid-way). */
    static void ensureScheduled(Context context) {
        if (pending(context) == null) return;
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js != null && js.getPendingJob(JOB_ID) == null) schedule(context, RETRY_MS);
    }

    private static void schedule(Context context, long delayMs) {
        Settings s = Settings.load(context);
        JobScheduler js = context.getSystemService(JobScheduler.class);
        if (js == null) return;
        try {
            js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, DownloadJob.class))
                .setMinimumLatency(delayMs)
                .setRequiredNetworkType(s.wifiOnly ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build());
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        DlState.installCrashLog(this);
        new Thread(() -> {
            try {
                run(getApplicationContext());
            } catch (Throwable ignored) {
            }
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** Version the app waits for, or null when nothing is waiting. */
    static String pending(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString("tag", null);
    }

    /** True when downloads must wait: "Jen Wi-Fi" is set and the phone is on mobile data. */
    static boolean waitsForWifi(Context context) {
        if (!Settings.load(context).wifiOnly) return false;
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        return cm == null || cm.isActiveNetworkMetered();
    }

    /**
     * Tries the waiting download now, when the app is open. The phone (e.g. Samsung battery
     * saving) can hold back the background job for a long time. Never call it on the UI thread.
     */
    static void runNow(Context context) {
        try {
            ensureScheduled(context);
            if (pending(context) == null || waitsForWifi(context)) return;
            run(context);
        } catch (Throwable ignored) {
            // never let a download take the app down
        }
    }

    /**
     * "Zkusit znovu" in Přehled: downloads the interrupted or failed AAPS types again. When the app
     * no longer waits for them (it gave up), waiting starts again for those types. Not on the UI thread.
     */
    static void retry(Context context) {
        if (pending(context) == null) {
            String tag = null;
            Set<String> only = new HashSet<>();
            JSONArray l = DlState.list(context);
            for (int i = 0; i < l.length(); i++) {
                JSONObject o = l.optJSONObject(i);
                if (o == null || !o.optString("key").startsWith("aaps:") || "running".equals(o.optString("state"))) continue;
                String v = o.optString("key").substring(5);
                if (v.endsWith(Settings.WEAR_SUFFIX)) v = v.substring(0, v.length() - Settings.WEAR_SUFFIX.length());
                if (Settings.isVariant(v)) only.add(v);
                if (tag == null && !o.optString("tag").isEmpty()) tag = o.optString("tag");
            }
            if (tag == null || only.isEmpty()) return;
            start(context, tag, only);
        }
        runNow(context);
    }

    private static synchronized void run(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE);
        String tag = prefs.getString("tag", null);
        if (tag == null) return;
        Settings s = Settings.load(context);
        if (s.user.isEmpty() || s.token.isEmpty() || s.variants.isEmpty()) {
            prefs.edit().clear().apply();
            return;
        }
        // Variants already downloaded for this tag, so a retry only fetches the rest.
        Set<String> done = new HashSet<>(prefs.getStringSet("done", new HashSet<>()));
        // Phone APKs, and with "Hodinky" also the watch APK of each (e.g. "fullReleaseWear").
        List<String> wanted = new ArrayList<>();
        Set<String> only = prefs.getStringSet("only", null);
        for (String variant : s.variants) {
            if (only != null && !only.contains(variant)) continue;
            wanted.add(variant);
            if (s.wear) wanted.add(variant + Settings.WEAR_SUFFIX);
        }
        for (String variant : wanted) {
            if (done.contains(variant)) continue;
            boolean watch = variant.endsWith(Settings.WEAR_SUFFIX);
            String artifact = watch
                    ? "aaps-" + tag + "-" + variant.substring(0, variant.length() - Settings.WEAR_SUFFIX.length()) + "-wear"
                    : "aaps-" + tag + "-" + variant;
            String key = "aaps:" + variant;
            JSONObject art;
            try {
                art = findArtifact(s, artifact);
            } catch (Exception ex) {
                continue; // GitHub not reachable: try again later
            }
            if (art == null) continue; // not built yet
            DlState.begin(context, key, "AAPS " + tag + " – " + Settings.label(watch
                    ? variant.substring(0, variant.length() - Settings.WEAR_SUFFIX.length()) : variant)
                    + (watch ? " ⌚ hodinky" : ""), tag);
            try {
                if (!download(context, art.getString("archive_download_url"), s.token, variant, key,
                        art.optLong("size_in_bytes"))) {
                    DlState.fail(context, key, "stažený soubor není platné APK");
                } else {
                    done.add(variant);
                    if (!watch) context.getSharedPreferences("info", MODE_PRIVATE).edit()
                            .putString("last_dl", tag + " (" + Settings.label(variant) + ")")
                            .putLong("last_dl_time", System.currentTimeMillis())
                            .apply();
                    prefs.edit().putStringSet("done", done).apply();
                    context.getSharedPreferences(READY, MODE_PRIVATE).edit().putString(variant, tag).apply();
                    DlState.done(context, key);
                    Export.afterDownload(context, variant, tag);
                    notifyReady(context, tag);
                }
            } catch (Exception ex) {
                // try again later
                DlState.fail(context, key, DlState.why(ex));
            }
        }
        if (done.containsAll(wanted)) {
            prefs.edit().clear().apply();
            DlState.forget(context, "aaps:");
        } else if (System.currentTimeMillis() - prefs.getLong("since", 0) > GIVE_UP_MS) {
            prefs.edit().clear().apply();
            for (String variant : wanted) {
                if (done.contains(variant)) continue;
                String key = "aaps:" + variant;
                if (!DlState.has(context, key)) DlState.begin(context, key, "AAPS " + tag + " – " + Settings.label(
                        variant.endsWith(Settings.WEAR_SUFFIX) ? variant.substring(0, variant.length() - Settings.WEAR_SUFFIX.length()) : variant)
                        + (variant.endsWith(Settings.WEAR_SUFFIX) ? " ⌚ hodinky" : ""), tag);
                DlState.fail(context, key, "za 4 hodiny se nenašlo hotové sestavení");
            }
            Notify.show(context, Notify.ID_READY, "AAPS " + tag + " se nepodařilo stáhnout",
                    "Podívej se do aplikace, jestli sestavení proběhlo. Hotové APK najdeš i na Google Disku.", null);
        } else {
            schedule(context, RETRY_MS);
        }
    }

    /** Downloaded APKs that wait for install: variant -> AAPS version. */
    static final String READY = "ready";

    /** The ready APKs as JSON: [{"variant": "fullRelease", "tag": "4.0.1"}, ...]. Only files that exist. */
    static JSONArray readyList(Context context) {
        JSONArray out = new JSONArray();
        SharedPreferences p = context.getSharedPreferences(READY, MODE_PRIVATE);
        for (String variant : new TreeSet<>(p.getAll().keySet())) {
            String tag = p.getString(variant, "");
            if (!ApkProvider.apkFile(context, variant).isFile()) continue;
            // Already installed in this version: nothing left to do, so drop it.
            if (Gdh.isInstalled(context, variant, tag) || aapsInstalled(context, variant, tag)) {
                ApkProvider.apkFile(context, variant).delete();
                p.edit().remove(variant).apply();
                continue;
            }
            try {
                out.put(new JSONObject().put("variant", variant).put("tag", tag)
                        .put("wear", variant.endsWith(Settings.WEAR_SUFFIX)));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** True when the phone APK of this AAPS type (Release only) is installed in exactly this version. */
    @SuppressWarnings("deprecation")
    static boolean aapsInstalled(Context context, String variant, String tag) {
        String pkg;
        switch (variant) {
            case "fullRelease":
                pkg = "info.nightscout.androidaps";
                break;
            case "aapsclientRelease":
                pkg = "info.nightscout.aapsclient";
                break;
            case "aapsclient2Release":
                pkg = "info.nightscout.aapsclient2";
                break;
            case "pumpcontrolRelease":
                pkg = "info.nightscout.aapspumpcontrol";
                break;
            default:
                return false;
        }
        try {
            String v = context.getPackageManager().getPackageInfo(pkg, 0).versionName;
            return v != null && v.split("-")[0].equals(tag);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Install intent for one ready APK, or null when it is not ready. */
    static Intent installIntent(Context context, String variant) {
        if (!context.getSharedPreferences(READY, MODE_PRIVATE).contains(variant)) return null;
        if (!ApkProvider.apkFile(context, variant).isFile()) return null;
        return new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ApkProvider.apkUri(variant), ApkProvider.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Share intent for a ready watch APK: the user sends it to the watch (e.g. with Wear Installer). */
    static Intent shareIntent(Context context, String variant) {
        if (!context.getSharedPreferences(READY, MODE_PRIVATE).contains(variant)) return null;
        if (!ApkProvider.apkFile(context, variant).isFile()) return null;
        Uri uri = ApkProvider.apkUri(variant);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(ApkProvider.MIME)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri("", uri));
        return Intent.createChooser(send, "Poslat APK pro hodinky");
    }

    /** Forgets the ready APKs and deletes their files. */
    static void clearReady(Context context) {
        SharedPreferences p = context.getSharedPreferences(READY, MODE_PRIVATE);
        for (String variant : p.getAll().keySet()) ApkProvider.apkFile(context, variant).delete();
        p.edit().clear().apply();
    }

    /** One notification: one APK opens the installer, more APKs open the app to pick one. */
    private static void notifyReady(Context context, String tag) {
        JSONArray list = readyList(context);
        if (list.length() == 0) return;
        if (list.length() == 1 && !list.optJSONObject(0).optBoolean("wear")) {
            String variant = list.optJSONObject(0).optString("variant");
            Notify.show(context, Notify.ID_READY, "AAPS " + tag + " je stažené (" + variant + ")",
                    "Ťukni a nainstaluj.", installIntent(context, variant));
        } else {
            Notify.show(context, Notify.ID_READY, "AAPS " + tag + " je stažené (" + list.length() + " varianty)",
                    "Ťukni a vyber, kterou nainstalovat.", null);
        }
    }

    /** The newest not expired artifact with this name ({"archive_download_url", "size_in_bytes", ...}), or null. */
    private static JSONObject findArtifact(Settings s, String name) throws Exception {
        String json = GitHub.get("/repos/" + s.user + "/AndroidAPS/actions/artifacts?per_page=5&name=" + name, s.token);
        if (json == null) return null;
        JSONArray list = new JSONObject(json).optJSONArray("artifacts");
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject a = list.getJSONObject(i);
            if (!a.optBoolean("expired")) return a;
        }
        return null;
    }

    /** Downloads the artifact zip and keeps the first .apk inside it. */
    private static boolean download(Context context, String url, String token, String variant, String key, long size)
            throws Exception {
        File tmp = new File(context.getFilesDir(), "download-" + variant + ".tmp");
        tmp.delete();
        HttpURLConnection c = GitHub.openDownload(url, token);
        boolean found = false;
        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : size;
        try (InputStream in = DlState.count(key, c.getInputStream(), total); ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory() || !e.getName().endsWith(".apk")) continue;
                try (OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = zip.read(buf)) > 0) out.write(buf, 0, n);
                }
                found = true;
                break;
            }
        } finally {
            c.disconnect();
        }
        // Only a complete, readable APK counts as downloaded (a cut off file must never look ready).
        if (!found || context.getPackageManager().getPackageArchiveInfo(tmp.getPath(), 0) == null) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(ApkProvider.apkFile(context, variant));
    }
}
