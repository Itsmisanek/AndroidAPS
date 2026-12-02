package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.content.SharedPreferences;

/** Settings the page gives to the app, so the background jobs can use them. */
final class Settings {
    private static final String PREFS = "settings";
    static final String VARIANT_FULL = "fullRelease";
    static final String VARIANT_CLIENT = "aapsclientRelease";

    final String user;
    final String token;
    final boolean autoBuild;
    final String variant;
    final boolean wifiOnly;

    private Settings(SharedPreferences p) {
        user = p.getString("user", "");
        token = p.getString("token", "");
        autoBuild = p.getBoolean("autoBuild", false);
        String v = p.getString("variant", VARIANT_CLIENT);
        variant = VARIANT_FULL.equals(v) ? VARIANT_FULL : VARIANT_CLIENT;
        wifiOnly = p.getBoolean("wifiOnly", true);
    }

    static Settings load(Context context) {
        return new Settings(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE));
    }

    static void save(Context context, String user, String token, boolean autoBuild,
                     String variant, boolean wifiOnly) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("user", user)
                .putString("token", token)
                .putBoolean("autoBuild", autoBuild)
                .putString("variant", variant)
                .putBoolean("wifiOnly", wifiOnly)
                .apply();
    }

    static void clearToken(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("token").apply();
    }

    boolean canAutoBuild() {
        return autoBuild && !user.isEmpty() && !token.isEmpty();
    }
}
