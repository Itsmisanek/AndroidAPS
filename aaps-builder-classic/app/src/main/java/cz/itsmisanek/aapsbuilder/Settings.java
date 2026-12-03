package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Settings the page gives to the app, so the background jobs can use them. */
final class Settings {
    private static final String PREFS = "settings";
    static final String VARIANT_FULL = "fullRelease";
    static final String VARIANT_CLIENT = "aapsclientRelease";
    static final String WEAR = "wear";
    /** Name ending of a watch APK in the download lists, e.g. "fullReleaseWear". */
    static final String WEAR_SUFFIX = "Wear";

    final String user;
    final String token;
    final boolean autoBuild;
    /** APKs to download to this phone: fullRelease and/or aapsclientRelease. */
    final List<String> variants = new ArrayList<>();
    final boolean wifiOnly;
    /** Also download the watch (Wear) APK of each variant. Stored as the word "wear" in "variants". */
    final boolean wear;

    private Settings(SharedPreferences p) {
        user = p.getString("user", "");
        token = p.getString("token", "");
        autoBuild = p.getBoolean("autoBuild", false);
        for (String v : p.getString("variants", VARIANT_CLIENT).split(",")) {
            if (WEAR.equals(v)) continue;
            if ((VARIANT_FULL.equals(v) || VARIANT_CLIENT.equals(v)) && !variants.contains(v)) variants.add(v);
        }
        wifiOnly = p.getBoolean("wifiOnly", true);
        wear = ("," + p.getString("variants", "") + ",").contains("," + WEAR + ",");
    }

    static Settings load(Context context) {
        return new Settings(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE));
    }

    static void save(Context context, String user, String token, boolean autoBuild,
                     String variants, boolean wifiOnly) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("user", user)
                .putString("token", token)
                .putBoolean("autoBuild", autoBuild)
                .putString("variants", variants)
                .putBoolean("wifiOnly", wifiOnly)
                .apply();
    }

    static void clearToken(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("token").apply();
    }

    boolean canAutoBuild() {
        return autoBuild && !user.isEmpty() && !token.isEmpty();
    }

    static String label(String variant) {
        return VARIANT_FULL.equals(variant) ? "AAPS" : "AAPSClient";
    }
}
