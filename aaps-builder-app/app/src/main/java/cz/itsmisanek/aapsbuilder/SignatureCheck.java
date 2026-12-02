package cz.itsmisanek.aapsbuilder;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * Decides if an APK can update the installed app, by the SHA-256 of the signing certificates.
 * Android allows an update when the APK is signed by the same key, or by a newer key whose
 * proof of rotation includes the installed key. The system installer makes the final check;
 * this only finds the clear mismatch early, to explain it in Czech.
 */
final class SignatureCheck {
    enum Result { SAME, DIFFERENT, UNKNOWN }

    private SignatureCheck() {
    }

    /**
     * @param installed certificates of the installed app (current one and its history)
     * @param apk certificates of the downloaded APK (current one and its history)
     * @param multipleSigners true when either side is signed by more than one key; then the sets must be equal
     */
    static Result compare(Collection<String> installed, Collection<String> apk, boolean multipleSigners) {
        if (installed == null || apk == null || installed.isEmpty() || apk.isEmpty()) return Result.UNKNOWN;
        Set<String> a = normalize(installed), b = normalize(apk);
        if (multipleSigners) return a.equals(b) ? Result.SAME : Result.DIFFERENT;
        for (String s : a) if (b.contains(s)) return Result.SAME;
        return Result.DIFFERENT;
    }

    private static Set<String> normalize(Collection<String> in) {
        Set<String> out = new HashSet<>();
        for (String s : in) if (s != null) out.add(s.toLowerCase().replace(":", ""));
        return out;
    }
}
