package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;

/**
 * GlucoDataHandler (GDH) and GDH Second from the official releases of pachi81/GlucoDataHandler.
 * They are not built, the release APKs are downloaded as they are. Each APK has a "kind":
 * gdh, gdh2 (Second), gdhWear, gdh2Wear. A kind is also the name of the file and the entry in
 * the ready list (DownloadJob.readyList), so the install and "send to watch" buttons work for it.
 */
final class Gdh {
    private static final String RELEASES = "/repos/pachi81/GlucoDataHandler/releases/latest";
    static final String PKG = "de.michelinside.glucodatahandler";
    static final String PKG_SECOND = PKG + ".second";
    private static final String PREFS = "gdh";
    private static final int NOTIFY_ID = 70;
    static final String[] KINDS = {"gdh", "gdh2", "gdhWear", "gdh2Wear"};

    private Gdh() {
    }

    /** Kind of a release file, or null when it is not a GlucoDataHandler APK. */
    static String kind(String fileName) {
        String n = fileName.toLowerCase();
        if (!n.startsWith("glucodatahandler") || !n.endsWith(".apk")) return null;
        boolean second = n.contains("second");
        boolean wear = n.contains("wear");
        return "gdh" + (second ? "2" : "") + (wear ? "Wear" : "");
    }

    /** Chosen kinds, stored by the page (Nastavení → GlucoDataHandler). */
    static List<String> chosen(Context c) {
        List<String> out = new ArrayList<>();
        String csv = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("kinds", "");
        for (String k : csv.split(",")) {
            for (String known : KINDS) if (known.equals(k) && !out.contains(k)) out.add(k);
        }
        return out;
    }

    static void saveChosen(Context c, String csv) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("kinds", csv == null ? "" : csv).apply();
    }

    /**
     * Looks at the newest release. With download=true (or a new release found by the background
     * check) the chosen APKs are downloaded. Never call it on the UI thread.
     * Returns {"state": "ok"|"error", "tag", "installed", "installed2", "downloaded": N, "waitWifi": bool}.
     */
    static synchronized JSONObject check(Context c, boolean background, boolean download) {
        JSONObject out = new JSONObject();
        try {
            out.put("installed", installed(c, PKG));
            out.put("installed2", installed(c, PKG_SECOND));
            String json = GitHub.get(RELEASES, "");
            if (json == null) return out.put("state", "error");
            JSONObject rel = new JSONObject(json);
            String tag = rel.optString("tag_name", "");
            out.put("tag", tag);
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String seen = p.getString("seen", null);
            boolean isNew = seen != null && !seen.equals(tag);
            if (background && seen == null) p.edit().putString("seen", tag).apply(); // first check: baseline only
            if (background && isNew) p.edit().putString("seen", tag).apply();
            if (!download && !(background && isNew)) return out.put("state", "ok");

            List<String> kinds = chosen(c);
            if (kinds.isEmpty()) {
                if (isNew) Notify.show(c, NOTIFY_ID, "Vyšla nová verze GlucoDataHandler " + tag,
                        "Otevři AAPS Builder, v Přehledu ji stáhneš.", null);
                return out.put("state", "ok");
            }
            if (Settings.load(c).wifiOnly && isMetered(c)) {
                if (isNew) Notify.show(c, NOTIFY_ID, "Vyšla nová verze GlucoDataHandler " + tag,
                        "Stáhnu ji, až budeš na Wi-Fi. Nebo otevři AAPS Builder a stáhni ji hned.", null);
                if (isNew) p.edit().putString("seen", seen).apply(); // try again on the next check
                return out.put("state", "ok").put("waitWifi", true);
            }
            int n = 0;
            JSONArray assets = rel.optJSONArray("assets");
            SharedPreferences ready = c.getSharedPreferences(DownloadJob.READY, Context.MODE_PRIVATE);
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String k = kind(a.optString("name"));
                if (k == null || !kinds.contains(k)) continue;
                if (tag.equals(ready.getString(k, "")) && ApkProvider.apkFile(c, k).isFile()) {
                    n++;
                    continue;
                }
                String key = "gdh:" + k;
                DlState.begin(c, key, label(k) + " " + tag, tag);
                boolean ok;
                try {
                    ok = download(c, a.getString("browser_download_url"), k, key, a.optLong("size"));
                } catch (Exception ex) {
                    DlState.fail(c, key, DlState.why(ex));
                    continue;
                }
                if (ok) {
                    ready.edit().putString(k, tag).apply();
                    DlState.done(c, key);
                    Export.afterDownload(c, k, tag);
                    n++;
                } else {
                    DlState.fail(c, key, "stažený soubor není platné APK");
                }
            }
            out.put("downloaded", n);
            if (n > 0 && (background || isNew)) {
                Notify.show(c, NOTIFY_ID, "GlucoDataHandler " + tag + " je stažený",
                        "Ťukni a vyber, co nainstalovat.", null);
            }
            return out.put("state", n > 0 ? "ok" : "error");
        } catch (Exception e) {
            try {
                out.put("state", "error");
            } catch (JSONException ignored) {
            }
            return out;
        }
    }

    private static boolean isMetered(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        return cm == null || cm.isActiveNetworkMetered();
    }

    /** True when the phone APK of this kind is already installed in exactly this version. */
    static boolean isInstalled(Context c, String kind, String tag) {
        String pkg = "gdh".equals(kind) ? PKG : "gdh2".equals(kind) ? PKG_SECOND : null;
        if (pkg == null || tag.isEmpty()) return false;
        return installed(c, pkg).replace("_SECOND", "").equals(tag);
    }

    /** Installed version name, or "" when the app is not on this phone. */
    @SuppressWarnings("deprecation")
    private static String installed(Context c, String pkg) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(pkg, 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** Name for the download list, e.g. "GDH Second ⌚ hodinky". */
    static String label(String kind) {
        String name = kind.startsWith("gdh2") ? "GDH Second" : "GlucoDataHandler";
        return kind.endsWith("Wear") ? name + " ⌚ hodinky" : name;
    }

    private static boolean download(Context c, String url, String kind, String key, long size) throws Exception {
        File tmp = new File(c.getFilesDir(), "gdh-" + kind + ".tmp");
        tmp.delete();
        HttpURLConnection conn = GitHub.openDownload(url, "");
        long total = conn.getContentLengthLong() > 0 ? conn.getContentLengthLong() : size;
        try (InputStream in = DlState.count(key, conn.getInputStream(), total); OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            conn.disconnect();
        }
        // Must be a real Android app of GlucoDataHandler.
        PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(tmp.getPath(), 0);
        if (pi == null || !pi.packageName.startsWith(PKG)) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(ApkProvider.apkFile(c, kind));
    }
}
