package cz.itsmisanek.aapsbuilder;

/**
 * AAPS release numbers like "4.0.1". The Android versionName adds a suffix
 * ("4.0.1-aapsclient"), and the versionCode is a separate number that does not follow
 * the release (AAPS keeps it the same over many releases). So both are compared on their own:
 * release numbers part by part as numbers (never as text, "4.10" is newer than "4.9"),
 * versionCode as a number.
 */
final class Release {
    private Release() {
    }

    /** The leading "1.2.3" part of a tag or versionName, or null when there is none. */
    static String of(String versionName) {
        if (versionName == null) return null;
        String s = versionName.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int i = 0;
        while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
        String r = s.substring(0, i);
        while (r.endsWith(".")) r = r.substring(0, r.length() - 1);
        if (r.isEmpty() || !Character.isDigit(r.charAt(0)) || r.contains("..")) return null;
        return r;
    }

    /**
     * Compares two release numbers. Returns a negative number, zero or a positive number.
     * Missing parts count as 0, so "4.0" equals "4.0.0". Throws for text that is not a release.
     */
    static int compare(String a, String b) {
        String ra = of(a), rb = of(b);
        if (ra == null || rb == null) throw new IllegalArgumentException("not a release: " + a + " / " + b);
        String[] pa = ra.split("\\."), pb = rb.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            long x = i < pa.length ? Long.parseLong(pa[i]) : 0;
            long y = i < pb.length ? Long.parseLong(pb[i]) : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    /** True when both are release numbers and a is newer than b. */
    static boolean newer(String a, String b) {
        return of(a) != null && of(b) != null && compare(a, b) > 0;
    }
}
