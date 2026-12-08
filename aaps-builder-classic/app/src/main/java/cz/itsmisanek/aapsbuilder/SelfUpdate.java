package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Updates AAPS Builder itself. The "AAPS Builder Classic" workflow (aaps-builder-classic.yml) builds the app
 * with versionCode = run number and keeps the APK as artifact "aaps-builder". When the newest
 * successful run is newer than this app, the APK is downloaded and offered for install.
 */
final class SelfUpdate {
    private static final String WORKFLOW = "aaps-builder-classic.yml";
    private static final String ARTIFACT = "aaps-builder";
    /** Name part for ApkProvider: the file is files/aaps-selfupdate.apk. */
    static final String NAME = "selfupdate";
    private static final String PREFS = "self_update";
    private static final int NOTIFY_ID = 60;

    private SelfUpdate() {
    }

    /**
     * Looks for a newer version and downloads it. Runs network calls, never call it on the UI thread.
     * Returns {"state": "none"|"ready"|"nowf"|"nologin"|"error", "version": "1.0.N", "code": N}.
     */
    static synchronized JSONObject check(Context c, boolean notify) {
        JSONObject out = new JSONObject();
        try {
            long own = ownCode(c);
            Settings s = Settings.load(c);
            if (s.user.isEmpty() || s.token.isEmpty()) return put(out, "nologin", 0);
            String json = GitHub.get("/repos/" + s.user + "/AndroidAPS/actions/workflows/" + WORKFLOW
                    + "/runs?status=success&branch=master&per_page=1", s.token);
            if (json == null) return put(out, "nowf", 0);
            JSONArray runs = new JSONObject(json).optJSONArray("workflow_runs");
            if (runs == null || runs.length() == 0) return put(out, "nowf", 0);
            JSONObject run = runs.getJSONObject(0);
            long code = run.getLong("run_number");
            File apk = ApkProvider.apkFile(c, NAME);
            SharedPreferences prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (code <= own) {
                apk.delete();
                DlState.done(c, "self");
                return put(out, "none", own);
            }
            if (!(prefs.getLong("ready", 0) == code && valid(c, apk, code))) {
                String url = findArtifact(s, run.getLong("id"));
                if (url == null) return put(out, "error", code);
                DlState.begin(c, "self", "AAPS Builder " + version(code), version(code));
                boolean ok;
                try {
                    ok = download(c, url, s.token, apk, code);
                } catch (Exception ex) {
                    DlState.fail(c, "self", DlState.why(ex));
                    return put(out, "error", code);
                }
                if (!ok) {
                    DlState.fail(c, "self", "stažený soubor není platné APK");
                    return put(out, "error", code);
                }
                DlState.done(c, "self");
                prefs.edit().putLong("ready", code).apply();
            }
            if (notify && prefs.getLong("notified", 0) != code) {
                prefs.edit().putLong("notified", code).apply();
                Notify.show(c, NOTIFY_ID, "Nová verze AAPS Builder " + version(code),
                        "Ťukni pro instalaci. Nainstaluje se přes starou, přihlášení zůstane.", installIntent());
            }
            return put(out, "ready", code);
        } catch (Exception e) {
            return put(out, "error", 0);
        }
    }

    /** Intent that opens the package installer for the downloaded APK. */
    static Intent installIntent() {
        return new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ApkProvider.apkUri(NAME), ApkProvider.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static boolean ready(Context c) {
        try {
            long code = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("ready", 0);
            return code > ownCode(c) && valid(c, ApkProvider.apkFile(c, NAME), code);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static String version(long code) {
        return "1.0." + code;
    }

    @SuppressWarnings("deprecation")
    private static long ownCode(Context c) throws PackageManager.NameNotFoundException {
        PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        return versionCode(pi);
    }

    @SuppressWarnings("deprecation")
    private static long versionCode(PackageInfo pi) {
        return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
    }

    /** The file must be this app (same package id) in exactly the expected version. */
    private static boolean valid(Context c, File apk, long code) {
        if (!apk.isFile()) return false;
        PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        return pi != null && c.getPackageName().equals(pi.packageName) && versionCode(pi) == code;
    }

    private static String findArtifact(Settings s, long runId) throws JSONException {
        String json = GitHub.get("/repos/" + s.user + "/AndroidAPS/actions/runs/" + runId + "/artifacts", s.token);
        if (json == null) return null;
        JSONArray list = new JSONObject(json).optJSONArray("artifacts");
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject a = list.getJSONObject(i);
            if (ARTIFACT.equals(a.optString("name")) && !a.optBoolean("expired")) {
                return a.getString("archive_download_url");
            }
        }
        return null;
    }

    private static boolean download(Context c, String url, String token, File apk, long code) throws Exception {
        File tmp = new File(c.getFilesDir(), "selfupdate.tmp");
        tmp.delete();
        HttpURLConnection conn = GitHub.openDownload(url, token);
        boolean found = false;
        try (InputStream in = DlState.count("self", conn.getInputStream(), conn.getContentLengthLong());
             ZipInputStream zip = new ZipInputStream(in)) {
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
            conn.disconnect();
        }
        if (!found || !valid(c, tmp, code)) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(apk);
    }

    private static JSONObject put(JSONObject o, String state, long code) {
        try {
            o.put("state", state);
            o.put("code", code);
            o.put("version", code > 0 ? version(code) : "");
        } catch (JSONException ignored) {
        }
        return o;
    }
}
