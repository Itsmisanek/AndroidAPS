package cz.itsmisanek.aapsbuilder;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The update of each phone app, step by step: start the existing "AAPS Auto Update" build
 * (only when nothing is running or ready yet), wait for its GitHub artifact, download it
 * (can go on after a break), check the APK, and keep it ready for install.
 * <p>
 * The state of each app is saved in SharedPreferences "updates" with commit(), so it
 * survives a closed app, a killed process and a phone restart. AAPS and AAPSClient each
 * have their own state; nothing done for one changes the other.
 */
final class Updater {
    private static final String PREFS = "updates";
    private static final int JOB_POLL = 2;
    private static final int JOB_DOWNLOAD = 3;
    private static final long POLL_MS = 3L * 60 * 1000;
    private static final long GIVE_UP_MS = 4L * 60 * 60 * 1000;
    /** A run created this long before our start still counts as ours (clocks differ a bit). */
    private static final long RUN_SLACK_MS = 2L * 60 * 1000;
    private static final int MAX_FAILURES = 3;

    /** Guards every load-change-save of the saved state. */
    private static final Object LOCK = new Object();
    /** Only one download at a time in this process. */
    private static final AtomicBoolean DOWNLOADING = new AtomicBoolean(false);

    private Updater() {
    }

    /** Set by the job when Android wants it to stop. */
    interface Stop {
        boolean stopped();
    }

    // ---------------------------------------------------------------- saved state

    static Pending load(Context c, AppKind k) {
        SharedPreferences s = prefs(c);
        String v = k.variant + "_";
        Pending p = new Pending();
        p.phase = Phase.parse(s.getString(v + "phase", null));
        p.tag = s.getString(v + "tag", "");
        p.since = s.getLong(v + "since", 0);
        p.runStatus = s.getString(v + "runStatus", "");
        p.runStartedAt = s.getLong(v + "runStartedAt", 0);
        p.artifactId = s.getLong(v + "artifactId", 0);
        p.artifactUrl = s.getString(v + "artifactUrl", "");
        p.artifactSize = s.getLong(v + "artifactSize", 0);
        p.artifactExpiresAt = s.getLong(v + "artifactExpiresAt", 0);
        p.bytes = s.getLong(v + "bytes", 0);
        p.apkName = s.getString(v + "apkName", "");
        p.apkCode = s.getLong(v + "apkCode", 0);
        p.apkSize = s.getLong(v + "apkSize", 0);
        p.error = s.getString(v + "error", "");
        p.onceMobile = s.getBoolean(v + "onceMobile", false);
        p.olderThanPhone = s.getBoolean(v + "olderThanPhone", false);
        p.missingPolls = s.getInt(v + "missingPolls", 0);
        p.failures = s.getInt(v + "failures", 0);
        return p;
    }

    static void save(Context c, AppKind k, Pending p) {
        String v = k.variant + "_";
        prefs(c).edit()
                .putString(v + "phase", p.phase.name())
                .putString(v + "tag", p.tag)
                .putLong(v + "since", p.since)
                .putString(v + "runStatus", p.runStatus)
                .putLong(v + "runStartedAt", p.runStartedAt)
                .putLong(v + "artifactId", p.artifactId)
                .putString(v + "artifactUrl", p.artifactUrl)
                .putLong(v + "artifactSize", p.artifactSize)
                .putLong(v + "artifactExpiresAt", p.artifactExpiresAt)
                .putLong(v + "bytes", p.bytes)
                .putString(v + "apkName", p.apkName)
                .putLong(v + "apkCode", p.apkCode)
                .putLong(v + "apkSize", p.apkSize)
                .putString(v + "error", p.error)
                .putBoolean(v + "onceMobile", p.onceMobile)
                .putBoolean(v + "olderThanPhone", p.olderThanPhone)
                .putInt(v + "missingPolls", p.missingPolls)
                .putInt(v + "failures", p.failures)
                .commit();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static File apkFile(Context c, AppKind k) {
        return ApkProvider.apkFile(c, k.variant);
    }

    private static File zipPart(Context c, AppKind k) {
        return new File(c.getFilesDir(), "artifact-" + k.variant + ".zip.part");
    }

    private static File apkTmp(Context c, AppKind k) {
        return new File(c.getFilesDir(), "download-" + k.variant + ".tmp");
    }

    /** Apps the user chose in Settings (AAPS, AAPSClient or both). */
    static List<AppKind> selected(Context c) {
        List<AppKind> out = new ArrayList<>();
        for (String v : Settings.load(c).variants) {
            AppKind k = AppKind.ofVariant(v);
            if (k != null) out.add(k);
        }
        return out;
    }

    // ---------------------------------------------------------------- older app versions

    /**
     * Auto AAPS up to 1.0.18 kept only aaps-VARIANT.apk, "last_dl" and the tag it waited for
     * ("download" prefs). Takes over what can still be used, once.
     */
    static void migrate(Context c) {
        synchronized (LOCK) {
            if (prefs(c).getBoolean("migrated", false)) return;
            SharedPreferences old = c.getSharedPreferences("download", Context.MODE_PRIVATE);
            String waitTag = old.getString("tag", null);
            long waitSince = old.getLong("since", 0);
            java.util.Set<String> done = old.getStringSet("done", new java.util.HashSet<>());
            for (AppKind k : AppKind.values()) {
                Pending p = load(c, k);
                if (p.phase != Phase.IDLE) continue;
                File f = apkFile(c, k);
                if (f.isFile()) {
                    ApkCheck.Result r = ApkCheck.check(c, f, k, null, 0);
                    if (r.ok) {
                        p.phase = Phase.READY;
                        p.tag = Release.of(r.versionName) != null ? Release.of(r.versionName) : r.versionName;
                        p.apkName = r.versionName;
                        p.apkCode = r.versionCode;
                        p.apkSize = f.length();
                        p.since = f.lastModified();
                        save(c, k, p);
                        continue;
                    }
                    // Not usable (or already installed): the old file only takes space.
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                if (waitTag != null && !done.contains(k.variant) && selected(c).contains(k)
                        && System.currentTimeMillis() - waitSince < GIVE_UP_MS) {
                    p.phase = Phase.BUILDING;
                    p.tag = waitTag;
                    p.since = waitSince;
                    save(c, k, p);
                }
            }
            old.edit().clear().apply();
            prefs(c).edit().putBoolean("migrated", true).commit();
        }
        reconcile(c, false);
        scheduleWork(c);
    }

    // ---------------------------------------------------------------- start

    /**
     * Gets an update ready for the given app (null = all chosen apps). Does nothing for an app
     * that is already being prepared or has a ready APK for this release, so a double tap, an
     * opened screen and the background check never start the same work twice.
     *
     * @param auto true from the background check: then the fork is made ready first, as before
     * @return "" or a Czech message for the user
     */
    static String prepare(Context c, AppKind only, boolean auto) {
        Settings s = Settings.load(c);
        if (s.user.isEmpty() || s.token.isEmpty()) return "Nejsi přihlášený.";
        String tag = UpdateCheckJob.lastSeen(c);
        if (Release.of(tag) == null) return "Nejdřív zkontroluj aktualizace.";
        List<AppKind> kinds = new ArrayList<>();
        if (only != null) kinds.add(only);
        else kinds.addAll(selected(c));
        String msg = "";
        synchronized (LOCK) {
            List<AppKind> started = new ArrayList<>();
            for (AppKind k : kinds) {
                Pending p = load(c, k);
                if (p.phase.working() && tag.equals(p.tag)) continue;
                if (p.phase == Phase.READY && tag.equals(p.tag) && apkFile(c, k).isFile()) continue;
                ApkCheck.Installed inst = ApkCheck.installed(c, k);
                if (auto && inst != null && Release.of(inst.name) != null
                        && Release.compare(inst.name, tag) >= 0) continue;
                Pending n = new Pending();
                n.phase = Phase.BUILDING;
                n.tag = tag;
                n.since = System.currentTimeMillis();
                save(c, k, n);
                started.add(k);
            }
            if (started.isEmpty()) {
                scheduleWork(c);
                return "";
            }
            // A finished result or a running build can be used: then no new build is started.
            boolean allBuilt = true;
            for (AppKind k : started) if (findArtifact(s, tag, k) == null) allBuilt = false;
            Run run = allBuilt ? null : latestRun(s);
            boolean running = run != null && !"completed".equals(run.status);
            if (!allBuilt && !running) {
                if (auto) ForkSetup.ensure(c, s.user, s.token);
                GitHub.Result r = GitHub.call("POST", "/repos/" + s.user + "/" + ForkSetup.REPO
                        + "/actions/workflows/" + ForkSetup.WORKFLOW + "/dispatches", s.token, "{\"ref\":\"master\"}");
                if (!r.ok()) {
                    String err = r.code == 404
                            ? "Ve forku chybí automatické sestavení. V Nastavení ťukni na „Znovu připravit můj fork“."
                            : r.code == 403 || r.code == 401
                            ? "Klíč nemá právo spouštět sestavení. V nastavení klíče dej Actions: Read and write."
                            : "Sestavení se nepodařilo spustit (" + r.code + "). Zkus to znovu.";
                    for (AppKind k : started) {
                        Pending p = load(c, k);
                        p.phase = Phase.BUILD_FAILED;
                        p.error = err;
                        save(c, k, p);
                    }
                    msg = err;
                }
            }
        }
        poll(c);
        scheduleWork(c);
        return msg;
    }

    /** "Opakovat stažení": downloads the same build result again, no new build. */
    static void retryDownload(Context c, AppKind k) {
        Settings s = Settings.load(c);
        synchronized (LOCK) {
            Pending p = load(c, k);
            if (p.phase.working() || p.phase == Phase.READY) return;
            if (!p.artifactUsable(System.currentTimeMillis())) {
                Artifact a = findArtifact(s, p.tag, k);
                if (a != null) setArtifact(p, a);
            }
            if (p.artifactUsable(System.currentTimeMillis())) {
                p.phase = Phase.DOWNLOADING;
                p.error = "";
                p.failures = 0;
                p.olderThanPhone = false;
                save(c, k, p);
            } else {
                p.phase = Phase.DOWNLOAD_FAILED;
                p.artifactId = 0;
                p.error = "Výsledek sestavení už na GitHubu není. Připrav aktualizaci znovu.";
                save(c, k, p);
            }
        }
        scheduleWork(c);
    }

    /** "Jednou stáhnout přes mobilní data": only this download, the Wi-Fi setting stays. */
    static void allowMobileOnce(Context c, AppKind k) {
        synchronized (LOCK) {
            Pending p = load(c, k);
            if (p.phase != Phase.WAIT_WIFI && p.phase != Phase.DOWNLOADING) return;
            p.onceMobile = true;
            p.phase = Phase.DOWNLOADING;
            save(c, k, p);
        }
        scheduleWork(c);
    }

    // ---------------------------------------------------------------- GitHub (read only)

    static final class Artifact {
        long id;
        String url;
        long size;
        long expiresAt;
    }

    static final class Run {
        String status;
        String conclusion;
        long createdAt;
        long startedAt;
    }

    /** The build result on GitHub (artifact "aaps-TAG-VARIANT"), null when there is none. */
    static Artifact findArtifact(Settings s, String tag, AppKind k) {
        String json = GitHub.get("/repos/" + s.user + "/" + ForkSetup.REPO
                + "/actions/artifacts?per_page=5&name=aaps-" + tag + "-" + k.variant, s.token);
        if (json == null) return null;
        try {
            JSONArray list = new JSONObject(json).optJSONArray("artifacts");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject a = list.getJSONObject(i);
                if (a.optBoolean("expired")) continue;
                Artifact r = new Artifact();
                r.id = a.getLong("id");
                r.url = a.getString("archive_download_url");
                r.size = a.optLong("size_in_bytes", 0);
                r.expiresAt = time(a.optString("expires_at", ""));
                return r;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Newest run of "AAPS Auto Update", null when it cannot be read. */
    static Run latestRun(Settings s) {
        String json = GitHub.get("/repos/" + s.user + "/" + ForkSetup.REPO
                + "/actions/workflows/" + ForkSetup.WORKFLOW + "/runs?per_page=1", s.token);
        if (json == null) return null;
        try {
            JSONArray runs = new JSONObject(json).optJSONArray("workflow_runs");
            if (runs == null || runs.length() == 0) return null;
            JSONObject r = runs.getJSONObject(0);
            Run run = new Run();
            run.status = r.optString("status", "");
            run.conclusion = r.optString("conclusion", "");
            run.createdAt = time(r.optString("created_at", ""));
            run.startedAt = time(r.optString("run_started_at", ""));
            return run;
        } catch (Exception e) {
            return null;
        }
    }

    private static void setArtifact(Pending p, Artifact a) {
        if (p.artifactId != a.id) p.bytes = 0;
        p.artifactId = a.id;
        p.artifactUrl = a.url;
        p.artifactSize = a.size;
        p.artifactExpiresAt = a.expiresAt;
    }

    static long time(String iso) {
        if (iso == null || iso.isEmpty() || "null".equals(iso)) return 0;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(iso).getTime();
        } catch (ParseException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- poll

    /** Looks at GitHub for apps that wait for their build. Never downloads. */
    static void poll(Context c) {
        Settings s = Settings.load(c);
        if (s.user.isEmpty() || s.token.isEmpty()) return;
        long now = System.currentTimeMillis();
        boolean metered = metered(c);
        Run run = null;
        boolean runRead = false;
        synchronized (LOCK) {
            for (AppKind k : AppKind.values()) {
                Pending p = load(c, k);
                if (p.phase != Phase.BUILDING && p.phase != Phase.WAIT_WIFI) continue;
                Artifact a = findArtifact(s, p.tag, k);
                if (a != null) {
                    setArtifact(p, a);
                    p.phase = (s.wifiOnly && !p.onceMobile && metered) ? Phase.WAIT_WIFI : Phase.DOWNLOADING;
                    p.error = "";
                    save(c, k, p);
                    continue;
                }
                if (p.phase == Phase.WAIT_WIFI) {
                    // the result was there before and is gone now
                    p.phase = Phase.NO_RESULT;
                    p.artifactId = 0;
                    p.error = "Výsledek sestavení už na GitHubu není. Připrav aktualizaci znovu.";
                    save(c, k, p);
                    continue;
                }
                if (!runRead) {
                    run = latestRun(s);
                    runRead = true;
                }
                if (run != null && run.createdAt >= p.since - RUN_SLACK_MS) {
                    p.runStatus = run.status;
                    p.runStartedAt = run.startedAt;
                    if ("completed".equals(run.status)) {
                        if ("success".equals(run.conclusion)) {
                            // GitHub can list a new artifact a little later than the run ends.
                            if (++p.missingPolls >= 2) {
                                p.phase = Phase.NO_RESULT;
                                p.error = "Sestavení skončilo, ale výsledek pro " + k.label
                                        + " na GitHubu není. Když používáš Google Disk, najdeš ho tam ve složce AAPS / " + p.tag + ".";
                            }
                        } else {
                            p.phase = Phase.BUILD_FAILED;
                            p.error = "Sestavení na GitHubu skončilo chybou. Podrobnosti najdeš v historii. Zkus ho připravit znovu.";
                        }
                    }
                } else if (run != null) {
                    p.runStatus = "";
                }
                if (p.phase == Phase.BUILDING && now - p.since > GIVE_UP_MS) {
                    p.phase = Phase.BUILD_FAILED;
                    p.error = "Sestavení se do 4 hodin nedokončilo. Podívej se do historie a zkus to znovu.";
                }
                save(c, k, p);
            }
        }
    }

    // ---------------------------------------------------------------- download

    /** Called by {@link DownloadJob}: looks at GitHub and downloads what may be downloaded now. */
    static void work(Context c, Stop stop) {
        poll(c);
        if (!DOWNLOADING.compareAndSet(false, true)) return;
        try {
            Settings s = Settings.load(c);
            boolean metered = metered(c);
            for (AppKind k : AppKind.values()) {
                if (stop.stopped()) return;
                Pending p;
                synchronized (LOCK) {
                    p = load(c, k);
                    if (p.phase == Phase.WAIT_WIFI && (!s.wifiOnly || p.onceMobile || !metered)) {
                        p.phase = Phase.DOWNLOADING;
                        save(c, k, p);
                    }
                    if (p.phase != Phase.DOWNLOADING) continue;
                    if (s.wifiOnly && !p.onceMobile && metered) {
                        p.phase = Phase.WAIT_WIFI;
                        save(c, k, p);
                        continue;
                    }
                }
                download(c, k, s, stop);
            }
        } finally {
            DOWNLOADING.set(false);
        }
    }

    private static void download(Context c, AppKind k, Settings s, Stop stop) {
        Pending p = load(c, k);
        File part = zipPart(c, k);
        long have = part.isFile() ? part.length() : 0;
        if (p.bytes != have) p.bytes = have;
        HttpURLConnection conn = null;
        try {
            conn = GitHub.openDownload(p.artifactUrl, s.token, have);
            boolean append = have > 0 && conn.getResponseCode() == 206;
            if (!append) p.bytes = 0;
            long lastSave = 0;
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    p.bytes += n;
                    long now = System.currentTimeMillis();
                    if (now - lastSave > 1000) {
                        lastSave = now;
                        saveBytes(c, k, p.bytes);
                    }
                    if (stop.stopped()) {
                        saveBytes(c, k, p.bytes);
                        return; // the job runs again later and goes on from here
                    }
                }
            }
        } catch (GitHub.HttpError e) {
            synchronized (LOCK) {
                Pending q = load(c, k);
                if (e.code == 410 || e.code == 404) {
                    q.artifactId = 0;
                    q.error = "Výsledek sestavení už na GitHubu není. Připrav aktualizaci znovu.";
                } else {
                    q.error = "Stažení se nepovedlo (" + e.code + "). Zkus to znovu.";
                }
                q.phase = Phase.DOWNLOAD_FAILED;
                save(c, k, q);
            }
            return;
        } catch (IOException e) {
            // Network lost: keep the part, try again a few times, then ask the user.
            synchronized (LOCK) {
                Pending q = load(c, k);
                q.bytes = part.isFile() ? part.length() : 0;
                if (++q.failures >= MAX_FAILURES) {
                    q.phase = Phase.DOWNLOAD_FAILED;
                    q.error = "Stažení se přerušilo. Zkontroluj připojení a stáhni ho znovu.";
                }
                save(c, k, q);
            }
            return;
        } finally {
            if (conn != null) conn.disconnect();
        }

        // Whole zip is here: take the APK out of it and check it.
        File tmp = apkTmp(c, k);
        String error = null;
        if (p.artifactSize > 0 && part.length() != p.artifactSize) {
            error = "Soubor se nestáhl celý. Stáhni ho znovu.";
        } else {
            try (ZipFile zip = new ZipFile(part)) {
                ZipEntry apk = null;
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (!e.isDirectory() && e.getName().endsWith(".apk")) {
                        apk = e;
                        break;
                    }
                }
                if (apk == null) {
                    error = "Ve výsledku sestavení není žádné APK.";
                } else {
                    try (InputStream in = zip.getInputStream(apk); OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
            } catch (IOException e) {
                error = "Soubor se nestáhl celý. Stáhni ho znovu.";
            }
        }
        //noinspection ResultOfMethodCallIgnored
        part.delete();
        ApkCheck.Result r = null;
        if (error == null) {
            r = ApkCheck.check(c, tmp, k, p.tag, 0);
            if (!r.ok) error = r.error;
        }
        synchronized (LOCK) {
            Pending q = load(c, k);
            q.bytes = 0;
            q.failures = 0;
            q.onceMobile = false;
            if (error != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                q.phase = Phase.BAD_FILE;
                q.error = error;
                q.olderThanPhone = r != null && r.olderThanPhone;
                save(c, k, q);
                return;
            }
            File dst = apkFile(c, k);
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            if (!tmp.renameTo(dst)) {
                q.phase = Phase.BAD_FILE;
                q.error = "Soubor se nepodařilo uložit. Stáhni ho znovu.";
                save(c, k, q);
                return;
            }
            q.phase = Phase.READY;
            q.error = "";
            q.olderThanPhone = false;
            q.apkName = r.versionName;
            q.apkCode = r.versionCode;
            q.apkSize = dst.length();
            save(c, k, q);
            c.getSharedPreferences("info", Context.MODE_PRIVATE).edit()
                    .putString("last_dl", q.tag + " (" + k.label + ")")
                    .putLong("last_dl_time", System.currentTimeMillis())
                    .apply();
            Notify.ready(c, k, q);
        }
    }

    private static void saveBytes(Context c, AppKind k, long bytes) {
        prefs(c).edit().putLong(k.variant + "_bytes", bytes).commit();
    }

    static boolean metered(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        return cm == null || cm.isActiveNetworkMetered();
    }

    static boolean downloadRunning() {
        return DOWNLOADING.get();
    }

    // ---------------------------------------------------------------- what is installed

    /**
     * Compares the saved state with the apps really installed (PackageManager).
     * An installed update clears its state, file, notification and reminder.
     *
     * @param deep also checks the ready APK file itself (slower, not on the UI thread)
     */
    static void reconcile(Context c, boolean deep) {
        synchronized (LOCK) {
            for (AppKind k : AppKind.values()) {
                Pending p = load(c, k);
                if (p.phase == Phase.IDLE) continue;
                ApkCheck.Installed inst = ApkCheck.installed(c, k);
                String instRel = inst == null ? null : Release.of(inst.name);
                if (p.phase == Phase.READY) {
                    boolean done = inst != null && (inst.code > p.apkCode || (inst.code == p.apkCode
                            && instRel != null && Release.of(p.apkName) != null
                            && Release.compare(instRel, p.apkName) >= 0));
                    if (done) {
                        clear(c, k);
                        continue;
                    }
                    File f = apkFile(c, k);
                    if (!f.isFile() || f.length() != p.apkSize) {
                        p.phase = Phase.BAD_FILE;
                        p.error = f.isFile() ? "Stažený soubor se změnil. Stáhni ho znovu."
                                : "Stažený soubor v telefonu chybí. Stáhni ho znovu.";
                        save(c, k, p);
                        Notify.cancelReady(c, k);
                        continue;
                    }
                    if (deep) {
                        ApkCheck.Result r = ApkCheck.check(c, f, k, p.tag, p.apkSize);
                        if (!r.ok) {
                            p.phase = Phase.BAD_FILE;
                            p.error = r.error;
                            p.olderThanPhone = r.olderThanPhone;
                            save(c, k, p);
                            Notify.cancelReady(c, k);
                        }
                    }
                } else if (p.phase != Phase.DOWNLOADING && instRel != null && Release.of(p.tag) != null
                        && Release.compare(instRel, p.tag) >= 0) {
                    // Installed another way in the meantime: this work is not needed any more.
                    clear(c, k);
                }
            }
        }
    }

    /** Forgets the work of one app (after install). */
    private static void clear(Context c, AppKind k) {
        //noinspection ResultOfMethodCallIgnored
        apkFile(c, k).delete();
        //noinspection ResultOfMethodCallIgnored
        zipPart(c, k).delete();
        save(c, k, new Pending());
        Notify.cancelReady(c, k);
        Reminder.cancel(c, k);
    }

    // ---------------------------------------------------------------- jobs

    /** Plans the background job that polls GitHub and downloads. */
    static void scheduleWork(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        Settings s = Settings.load(c);
        boolean poll = false, dl = false, anyNet = !s.wifiOnly;
        for (AppKind k : AppKind.values()) {
            Pending p = load(c, k);
            if (p.phase == Phase.BUILDING) poll = true;
            if (p.phase == Phase.DOWNLOADING || p.phase == Phase.WAIT_WIFI) {
                dl = true;
                if (p.onceMobile) anyNet = true;
            }
        }
        ComponentName cn = new ComponentName(c, DownloadJob.class);
        try {
            if (poll) {
                if (js.getPendingJob(JOB_POLL) == null) {
                    js.schedule(new JobInfo.Builder(JOB_POLL, cn)
                            .setMinimumLatency(POLL_MS)
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                            .setPersisted(true)
                            .build());
                }
            } else {
                js.cancel(JOB_POLL);
            }
            // Do not replace the job while it downloads: that would stop the download.
            if (dl && !DOWNLOADING.get()) {
                JobInfo old = js.getPendingJob(JOB_DOWNLOAD);
                int net = anyNet ? JobInfo.NETWORK_TYPE_ANY : JobInfo.NETWORK_TYPE_UNMETERED;
                if (old == null || old.getNetworkType() != net) {
                    js.schedule(new JobInfo.Builder(JOB_DOWNLOAD, cn)
                            .setRequiredNetworkType(net)
                            .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                            .setPersisted(true)
                            .build());
                }
            } else if (!dl) {
                js.cancel(JOB_DOWNLOAD);
            }
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- for the page

    /** The card of one app, as the page shows it. Reads only local facts (fast). */
    static JSONObject card(Context c, AppKind k) {
        Settings s = Settings.load(c);
        StatusModel.In in = new StatusModel.In();
        in.label = k.label;
        ApkCheck.Installed inst = ApkCheck.installed(c, k);
        if (inst != null) {
            in.installedName = inst.name;
            in.installedCode = inst.code;
        }
        in.latestTag = UpdateCheckJob.lastSeen(c);
        in.checkedAt = UpdateCheckJob.lastCheckOk(c);
        in.lastCheckFailed = UpdateCheckJob.lastCheckFailed(c);
        in.p = load(c, k);
        in.wifiOnly = s.wifiOnly;
        in.onMeteredNetwork = metered(c);
        in.now = System.currentTimeMillis();
        StatusModel.Out o = StatusModel.evaluate(in);
        JSONObject j = new JSONObject();
        try {
            j.put("variant", k.variant);
            j.put("label", k.label);
            j.put("ringValue", o.ringValue);
            j.put("ringLabel", o.ringLabel);
            j.put("tone", o.tone);
            j.put("title", o.title);
            j.put("lines", new JSONArray(o.lines));
            j.put("progress", o.progress);
            j.put("percent", o.percent);
            j.put("error", o.error);
            j.put("action", o.action.name());
            j.put("actionLabel", o.action.label);
            j.put("extraId", o.extraId);
            j.put("extraLabel", o.extraLabel);
            j.put("phase", in.p.phase.name());
            j.put("tag", in.p.tag);
        } catch (Exception ignored) {
        }
        return j;
    }
}
