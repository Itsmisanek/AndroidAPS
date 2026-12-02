package cz.itsmisanek.aapsbuilder;

/**
 * The two phone apps Auto AAPS can keep up to date. The package ids come from
 * app/build.gradle.kts of AndroidAPS (flavors "full" and "aapsclient").
 * The watch app (wear module) uses the SAME package id as the phone app, so a watch APK
 * is told apart by its "android.hardware.type.watch" feature, not by its id.
 */
enum AppKind {
    AAPS("fullRelease", "AAPS", "info.nightscout.androidaps"),
    CLIENT("aapsclientRelease", "AAPSClient", "info.nightscout.aapsclient");

    /** Build variant, also part of the GitHub artifact name "aaps-TAG-VARIANT". */
    final String variant;
    final String label;
    final String pkg;

    AppKind(String variant, String label, String pkg) {
        this.variant = variant;
        this.label = label;
        this.pkg = pkg;
    }

    static AppKind ofVariant(String variant) {
        for (AppKind k : values()) if (k.variant.equals(variant)) return k;
        return null;
    }

    /** Name of the app with this package id, for error texts. Null for other packages. */
    static String labelOfPackage(String pkg) {
        for (AppKind k : values()) if (k.pkg.equals(pkg)) return k.label;
        return null;
    }
}
