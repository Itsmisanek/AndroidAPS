package cz.itsmisanek.aapsbuilder;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Turns the facts about one app into what its card shows: the version in the phone,
 * one line on the update, and the ONE action of the pink button.
 * Plain Java with no Android classes, so it is tested by unit tests.
 */
final class StatusModel {
    /** How old a successful release check may be and still count as "verified". */
    static final long FRESH_MS = 24L * 60 * 60 * 1000;

    enum Action {
        CHECK("Zkontrolovat aktualizace"),
        PREPARE("Připravit aktualizaci"),
        PROGRESS("Zobrazit průběh"),
        INSTALL("Nainstalovat"),
        RETRY_DOWNLOAD("Opakovat stažení");

        final String label;

        Action(String label) {
            this.label = label;
        }
    }

    /** Facts in. */
    static final class In {
        String label = "AAPS";
        /** versionName / versionCode from PackageManager, null when not installed. */
        String installedName;
        long installedCode;
        /** Newest release this app knows about, "" when none. */
        String latestTag = "";
        /** Time of the last successful check (0 = never), and if the last try failed. */
        long checkedAt;
        boolean lastCheckFailed;
        Pending p = new Pending();
        boolean wifiOnly;
        boolean onMeteredNetwork;
        long now;
        TimeZone tz = TimeZone.getDefault();
    }

    /** What the card shows. */
    static final class Out {
        String ringValue;
        String ringLabel;
        /** ok, new, wait, bad: the color of the ring. */
        String tone;
        String title;
        final List<String> lines = new ArrayList<>();
        String progress = "";
        /** 0..100, or -1 when the total is not known (show a running bar), or -2 for no bar. */
        int percent = -2;
        String error = "";
        Action action;
        /** Second, smaller action, e.g. one download over mobile data. "" for none. */
        String extraId = "";
        String extraLabel = "";
    }

    static boolean installed(In in) {
        return in.installedName != null;
    }

    static Out evaluate(In in) {
        Out o = new Out();
        Pending p = in.p;
        boolean inst = installed(in);
        String instRelease = inst ? Release.of(in.installedName) : null;
        o.ringValue = inst ? (instRelease != null ? instRelease : in.installedName) : "–";
        o.ringLabel = inst ? "V telefonu" : "Není v telefonu";

        boolean fresh = in.checkedAt > 0 && !in.lastCheckFailed && in.now - in.checkedAt < FRESH_MS;
        boolean knowLatest = Release.of(in.latestTag) != null;
        if (knowLatest) {
            String when = in.checkedAt > 0 ? time(in.checkedAt, in) : "";
            if (fresh) o.lines.add("Nejnovější vydání: " + in.latestTag + (when.isEmpty() ? "" : " · ověřeno " + when));
            else o.lines.add("Poslední známé vydání: " + in.latestTag + (when.isEmpty() ? "" : " · kontrola " + when));
        }
        if (p.phase == Phase.READY && !p.apkName.isEmpty()) {
            o.lines.add("Stažené APK: " + shown(p.apkName) + " · versionCode " + p.apkCode);
        }
        o.error = p.error == null ? "" : p.error;

        switch (p.phase) {
            case READY: {
                if (inst && p.apkCode < in.installedCode) {
                    o.tone = "ok";
                    o.title = "V telefonu už máš novější verzi.";
                    o.action = Action.CHECK;
                    return o;
                }
                if (inst && p.apkCode == in.installedCode && instRelease != null
                        && Release.of(p.apkName) != null && Release.compare(p.apkName, instRelease) <= 0) {
                    break; // already installed: fall through to the normal state
                }
                o.tone = "new";
                o.title = inst ? "Aktualizace je stažená a čeká na instalaci."
                        : in.label + " zatím v tomto telefonu není. Instalace je stažená a čeká.";
                o.progress = "Staženo. Připraveno k instalaci.";
                o.action = Action.INSTALL;
                return o;
            }
            case BUILDING:
                o.tone = "wait";
                o.title = "Připravuje se aktualizace " + p.tag + ".";
                if ("queued".equals(p.runStatus)) o.progress = "Čeká ve frontě.";
                else if ("in_progress".equals(p.runStatus) && p.runStartedAt > 0)
                    o.progress = "Sestavuje se od " + time(p.runStartedAt, in) + ".";
                else if ("in_progress".equals(p.runStatus)) o.progress = "Sestavuje se.";
                else o.progress = "Čeká na spuštění sestavení.";
                o.percent = -1;
                o.action = Action.PROGRESS;
                return o;
            case WAIT_WIFI:
                o.tone = "wait";
                o.title = "Aktualizace " + p.tag + " je sestavená.";
                o.progress = "Sestavení je hotové. Čeká na Wi-Fi.";
                o.action = Action.PROGRESS;
                o.extraId = "once_mobile";
                o.extraLabel = "Jednou stáhnout přes mobilní data";
                return o;
            case DOWNLOADING:
                o.tone = "wait";
                o.title = "Stahuje se aktualizace " + p.tag + ".";
                if (p.artifactSize > 0 && p.bytes <= p.artifactSize) {
                    o.progress = "Stahuje se · " + mb(p.bytes) + " z " + mb(p.artifactSize) + " MB";
                    o.percent = (int) (p.bytes * 100 / p.artifactSize);
                } else {
                    o.progress = "Stahuje se · " + mb(p.bytes) + " MB";
                    o.percent = -1;
                }
                o.action = Action.PROGRESS;
                if (in.wifiOnly && !p.onceMobile && in.onMeteredNetwork) {
                    o.progress = "Stahování čeká na Wi-Fi · staženo " + mb(p.bytes) + " MB";
                    o.extraId = "once_mobile";
                    o.extraLabel = "Jednou stáhnout přes mobilní data";
                }
                return o;
            case DOWNLOAD_FAILED:
            case BAD_FILE:
                if (p.olderThanPhone) {
                    o.tone = "ok";
                    o.title = "V telefonu už máš novější verzi.";
                    o.action = Action.CHECK;
                    return o;
                }
                o.tone = "bad";
                if (p.artifactUsable(in.now)) {
                    o.title = p.phase == Phase.BAD_FILE ? "Stažený soubor nejde použít." : "Stažení se nepovedlo.";
                    o.action = Action.RETRY_DOWNLOAD;
                } else {
                    o.title = "Výsledek sestavení už na GitHubu není.";
                    o.action = Action.PREPARE;
                }
                return o;
            case BUILD_FAILED:
                o.tone = "bad";
                o.title = "Sestavení " + p.tag + " se nepovedlo.";
                o.action = Action.PREPARE;
                return o;
            case NO_RESULT:
                o.tone = "bad";
                o.title = "Výsledek sestavení na GitHubu není.";
                o.action = Action.CHECK;
                return o;
            default:
                break;
        }

        // Nothing is going on (or the ready APK is already installed).
        boolean newer = knowLatest && (!inst || instRelease == null || Release.newer(in.latestTag, instRelease));
        if (!inst) {
            o.tone = "new";
            o.title = in.label + " zatím v tomto telefonu není nainstalované.";
            o.action = knowLatest ? Action.PREPARE : Action.CHECK;
        } else if (!knowLatest) {
            o.tone = "bad";
            o.title = "Dostupnou verzi se nepodařilo ověřit.";
            o.action = Action.CHECK;
        } else if (newer) {
            o.tone = "new";
            o.title = "Je dostupná nová verze.";
            o.action = Action.PREPARE;
        } else if (!fresh) {
            // Never call the app up to date on an old or failed check.
            o.tone = "bad";
            o.title = "Dostupnou verzi se nepodařilo ověřit.";
            o.action = Action.CHECK;
        } else {
            o.tone = "ok";
            o.title = "V telefonu máš aktuální verzi.";
            o.action = Action.CHECK;
        }
        return o;
    }

    /** "4.0.1-aapsclient" -> "4.0.1". */
    static String shown(String versionName) {
        String r = Release.of(versionName);
        return r != null ? r : versionName;
    }

    static String mb(long bytes) {
        long m = bytes / (1024 * 1024);
        return Long.toString(m);
    }

    private static String time(long t, In in) {
        SimpleDateFormat today = new SimpleDateFormat("yyyyMMdd", Locale.ROOT);
        today.setTimeZone(in.tz);
        boolean sameDay = today.format(new Date(t)).equals(today.format(new Date(in.now)));
        SimpleDateFormat f = new SimpleDateFormat(sameDay ? "H:mm" : "d. M. H:mm", Locale.ROOT);
        f.setTimeZone(in.tz);
        return f.format(new Date(t));
    }
}
