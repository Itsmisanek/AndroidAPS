package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What every download is doing, so Přehled can show it: running (with progress), interrupted
 * (the app or phone stopped it half way) or failed. A started download is written to disk at once;
 * if the app is closed before it ends, the entry stays "running" on disk but no thread runs it,
 * so after the next start it reads as "interrupted".
 */
final class DlState {
    private static final String PREFS = "dlstate";
    private static final String CRASH = "crash";
    /** Downloads running in this process: key -> {bytes done, bytes total (0 = unknown)}. */
    private static final Map<String, long[]> RUNNING = new ConcurrentHashMap<>();

    private DlState() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** A download starts. Saved with commit() so it is on disk even if the app is killed right after. */
    static void begin(Context c, String key, String label, String tag) {
        RUNNING.put(key, new long[]{0, 0});
        try {
            prefs(c).edit().putString(key, new JSONObject().put("label", label).put("state", "running").put("tag", tag)
                    .put("time", System.currentTimeMillis()).toString()).commit();
        } catch (Exception ignored) {
        }
    }

    static boolean has(Context c, String key) {
        return prefs(c).contains(key);
    }

    /** The download is complete: nothing left to show. */
    static void done(Context c, String key) {
        RUNNING.remove(key);
        prefs(c).edit().remove(key).commit();
    }

    /** The download stopped with an error (network, GitHub, broken file). */
    static void fail(Context c, String key, String why) {
        RUNNING.remove(key);
        String old = prefs(c).getString(key, null);
        try {
            JSONObject o = old == null ? new JSONObject() : new JSONObject(old);
            o.put("state", "failed").put("why", why == null ? "" : why).put("time", System.currentTimeMillis());
            prefs(c).edit().putString(key, o.toString()).commit();
        } catch (Exception ignored) {
        }
    }

    /** Forgets all entries whose key starts with prefix (e.g. "aaps:" when a new AAPS download starts). */
    static void forget(Context c, String prefix) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : prefs(c).getAll().keySet()) if (k.startsWith(prefix) && !RUNNING.containsKey(k)) e.remove(k);
        e.commit();
    }

    /** True when some entry with this prefix is running in this process right now. */
    static boolean running(String prefix) {
        for (String k : RUNNING.keySet()) if (k.startsWith(prefix)) return true;
        return false;
    }

    /** Wraps a download stream so the bytes read are counted for the progress shown in the app. */
    static InputStream count(String key, InputStream in, long total) {
        long[] p = RUNNING.get(key);
        if (p != null) p[1] = Math.max(total, 0);
        return new FilterInputStream(in) {
            @Override
            public int read() throws IOException {
                int b = super.read();
                if (b >= 0 && p != null) p[0]++;
                return b;
            }

            @Override
            public int read(byte[] buf, int off, int len) throws IOException {
                int n = super.read(buf, off, len);
                if (n > 0 && p != null) p[0] += n;
                return n;
            }
        };
    }

    /** Short error text for the user. */
    static String why(Throwable t) {
        if (t == null) return "";
        String m = t.getMessage();
        if (t instanceof java.net.SocketTimeoutException) return "spojení přestalo odpovídat";
        if (t instanceof java.net.UnknownHostException) return "není internet";
        if (t instanceof java.io.EOFException) return "spojení se přerušilo";
        if (t instanceof java.net.SocketException) return "spojení se přerušilo";
        return t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }

    /**
     * All entries for the page: [{"key", "label", "state": "running"|"interrupted"|"failed",
     * "why", "time", "done", "total"}], plus the last crash of the app as {"key": "crash", ...}.
     */
    static JSONArray list(Context c) {
        JSONArray out = new JSONArray();
        for (Map.Entry<String, ?> e : new TreeMap<>(prefs(c).getAll()).entrySet()) {
            try {
                JSONObject o = new JSONObject(String.valueOf(e.getValue()));
                o.put("key", e.getKey());
                long[] p = RUNNING.get(e.getKey());
                if (p != null) o.put("state", "running").put("done", p[0]).put("total", p[1]);
                else if ("running".equals(o.optString("state"))) o.put("state", "interrupted");
                out.put(o);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** Remembers why the app fell down, so Přehled can show it after the next start. */
    static void installCrashLog(Context context) {
        final Context c = context.getApplicationContext();
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        if (prev instanceof CrashLog) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashLog(c, prev));
    }

    /** Hides the crash note (the user tapped "OK"). */
    static void clearCrash(Context c) {
        prefs(c).edit().remove(CRASH).commit();
    }

    private static final class CrashLog implements Thread.UncaughtExceptionHandler {
        private final Context c;
        private final Thread.UncaughtExceptionHandler prev;

        CrashLog(Context c, Thread.UncaughtExceptionHandler prev) {
            this.c = c;
            this.prev = prev;
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String s = sw.toString();
                if (s.length() > 1500) s = s.substring(0, 1500);
                prefs(c).edit().putString(CRASH, new JSONObject().put("label", "AAPS Builder spadl")
                        .put("state", "crash").put("why", s).put("time", System.currentTimeMillis()).toString()).commit();
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(t, e);
        }
    }
}
