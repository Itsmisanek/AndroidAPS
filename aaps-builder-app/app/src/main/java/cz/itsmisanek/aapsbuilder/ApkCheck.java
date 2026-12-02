package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

/**
 * Checks a downloaded APK on the phone before it goes to the system installer:
 * complete and readable, the right app (not the watch app), the expected release,
 * not older than the installed app, and signed by the same key as the installed app.
 * The system installer still makes the final decision.
 */
final class ApkCheck {
    static final String WATCH_FEATURE = "android.hardware.type.watch";

    static final class Result {
        boolean ok;
        /** Czech text for the user when not ok. */
        String error = "";
        /** True when the phone already has this or a newer version. */
        boolean olderThanPhone;
        String versionName = "";
        long versionCode;
        /** False when there was nothing to compare with (first install) or it could not be read. */
        boolean signatureChecked;

        static Result fail(String error) {
            Result r = new Result();
            r.error = error;
            return r;
        }
    }

    private ApkCheck() {
    }

    /** Version of the installed app, or null when it is not installed. */
    static final class Installed {
        final String name;
        final long code;

        Installed(String name, long code) {
            this.name = name == null ? "" : name;
            this.code = code;
        }
    }

    @SuppressWarnings("deprecation")
    static Installed installed(Context context, AppKind kind) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(kind.pkg, 0);
            return new Installed(pi.versionName, versionCode(pi));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /**
     * @param expectedTag the release this file should be, or null to skip that check
     * @param expectedSize the known size of the file, or 0 to skip that check
     */
    @SuppressWarnings("deprecation")
    static Result check(Context context, File file, AppKind kind, String expectedTag, long expectedSize) {
        if (file == null || !file.isFile()) return Result.fail("Stažený soubor v telefonu chybí. Stáhni ho znovu.");
        if (file.length() == 0 || (expectedSize > 0 && file.length() != expectedSize)) {
            return Result.fail("Soubor se nestáhl celý. Stáhni ho znovu.");
        }
        // A cut off file has no central directory at its end, so it cannot be opened as a zip.
        try (ZipFile zip = new ZipFile(file)) {
            if (zip.getEntry("AndroidManifest.xml") == null) {
                return Result.fail("Soubor není APK aplikace. Stáhni ho znovu.");
            }
        } catch (IOException e) {
            return Result.fail("Soubor se nestáhl celý. Stáhni ho znovu.");
        }

        PackageManager pm = context.getPackageManager();
        int flags = PackageManager.GET_CONFIGURATIONS | PackageManager.GET_SIGNATURES;
        if (Build.VERSION.SDK_INT >= 28) flags |= PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo apk = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (apk == null) return Result.fail("Soubor nejde přečíst jako APK. Stáhni ho znovu.");

        if (!kind.pkg.equals(apk.packageName)) {
            String other = AppKind.labelOfPackage(apk.packageName);
            return Result.fail(other != null
                    ? "Tento soubor je pro " + other + ". Vybraná aplikace je " + kind.label + "."
                    : "Tento soubor patří jiné aplikaci (" + apk.packageName + "). Vybraná aplikace je " + kind.label + ".");
        }
        if (apk.reqFeatures != null) {
            for (FeatureInfo f : apk.reqFeatures) {
                if (WATCH_FEATURE.equals(f.name)) {
                    return Result.fail("Tento soubor je verze " + kind.label
                            + " pro hodinky. Jako aktualizaci telefonu ho nenabízím.");
                }
            }
        }

        Result r = new Result();
        r.versionName = apk.versionName == null ? "" : apk.versionName;
        r.versionCode = versionCode(apk);
        if (expectedTag != null && Release.of(expectedTag) != null && Release.of(r.versionName) != null
                && Release.compare(r.versionName, expectedTag) != 0) {
            r.error = "Soubor obsahuje verzi " + Release.of(r.versionName) + ", ale čekala se " + expectedTag + ". Stáhni ho znovu.";
            return r;
        }

        PackageInfo inst;
        try {
            int iflags = PackageManager.GET_SIGNATURES;
            if (Build.VERSION.SDK_INT >= 28) iflags |= PackageManager.GET_SIGNING_CERTIFICATES;
            inst = pm.getPackageInfo(kind.pkg, iflags);
        } catch (PackageManager.NameNotFoundException e) {
            inst = null;
        }
        if (inst != null) {
            long instCode = versionCode(inst);
            String instRelease = Release.of(inst.versionName);
            boolean older = r.versionCode < instCode
                    || (r.versionCode == instCode && instRelease != null && Release.of(r.versionName) != null
                    && Release.compare(r.versionName, instRelease) < 0);
            if (older) {
                r.olderThanPhone = true;
                r.error = "V telefonu už máš novější verzi.";
                return r;
            }
            boolean[] multiA = new boolean[1], multiB = new boolean[1];
            List<String> a = certs(inst, multiA), b = certs(apk, multiB);
            SignatureCheck.Result s = SignatureCheck.compare(a, b, multiA[0] || multiB[0]);
            if (s == SignatureCheck.Result.DIFFERENT) {
                r.error = "Aktualizace má jiný podpis než " + kind.label
                        + " v telefonu. Zkontroluj, že pro sestavení používáš původní podpisový klíč.";
                return r;
            }
            r.signatureChecked = s == SignatureCheck.Result.SAME;
        }
        r.ok = true;
        return r;
    }

    @SuppressWarnings("deprecation")
    static long versionCode(PackageInfo pi) {
        return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
    }

    /** SHA-256 of the signing certificates, with the key history when Android gives it. */
    @SuppressWarnings("deprecation")
    private static List<String> certs(PackageInfo pi, boolean[] multi) {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            SigningInfo si = pi.signingInfo;
            if (si.hasMultipleSigners()) {
                multi[0] = true;
                sigs = si.getApkContentsSigners();
            } else {
                sigs = si.getSigningCertificateHistory();
            }
        }
        if (sigs == null || sigs.length == 0) {
            sigs = pi.signatures;
            if (sigs != null && sigs.length > 1) multi[0] = true;
        }
        List<String> out = new ArrayList<>();
        if (sigs == null) return out;
        for (Signature s : sigs) out.add(sha256(s.toByteArray()));
        return out;
    }

    private static String sha256(byte[] data) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }
}
