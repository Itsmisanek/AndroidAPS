package cz.itsmisanek.aapsbuilder;

/** Saved state of the update of one app (see {@link Updater} for how it is stored). */
final class Pending {
    Phase phase = Phase.IDLE;
    /** Release the work is for, e.g. "4.0.1". */
    String tag = "";
    /** When the work started (ms). */
    long since;
    /** Last known GitHub run: "queued", "in_progress", "completed" or "". */
    String runStatus = "";
    long runStartedAt;
    /** The GitHub artifact with the build result (0 = not found yet). */
    long artifactId;
    String artifactUrl = "";
    /** Size of the artifact zip, 0 when not known. */
    long artifactSize;
    long artifactExpiresAt;
    /** Bytes of the zip on the phone so far. */
    long bytes;
    /** Ready APK: its versionName, versionCode and file size. */
    String apkName = "";
    long apkCode;
    long apkSize;
    /** Czech text that says what went wrong, or "". */
    String error = "";
    /** One download over mobile data was allowed for this result (the setting stays). */
    boolean onceMobile;
    /** The file is fine, but the phone already has this or a newer version. */
    boolean olderThanPhone;
    /** Polls that saw a finished run with no artifact. */
    int missingPolls;
    /** Download tries in a row that broke off (network lost etc.). */
    int failures;

    boolean artifactUsable(long now) {
        return artifactId > 0 && (artifactExpiresAt == 0 || artifactExpiresAt > now);
    }
}
