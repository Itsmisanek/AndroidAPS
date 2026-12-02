package cz.itsmisanek.aapsbuilder;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Shows the bundled web app (assets/index.html). The page talks to the GitHub API itself;
 * the token it is given stays in this app's private WebView storage on the phone.
 */
public class MainActivity extends Activity {
    // A fixed https origin, so the page gets its own localStorage and GitHub's CORS accepts it.
    private static final String BASE = "https://aaps-builder.local/";
    private WebView web;
    /** Actions that are running now ("variant:action"), so a double tap does nothing. */
    private static final Set<String> BUSY = Collections.synchronizedSet(new HashSet<>());
    /** App that waits for the "install unknown apps" permission, "" for none. */
    private volatile String waitPermission = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#C2185B"));
        getWindow().setNavigationBarColor(Color.parseColor("#FFF5F9"));
        // light navigation bar needs dark buttons (Android 8+)
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#FFF5F9"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);

        // Lets the page hand its settings to the background jobs (AapsNative.save / clear).
        web.addJavascriptInterface(new Bridge(), "AapsNative");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (BASE.startsWith(uri.getScheme() + "://" + uri.getHost())) return false;
                openExternal(uri);
                return true;
            }
        });

        // Ask once for permission to show notifications (Android 13 and newer).
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        // The background check must never stop the app from opening.
        try {
            UpdateCheckJob.schedule(this);
            UpdateCheckJob.checkNow(this);
        } catch (RuntimeException ignored) {
        }
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            try {
                Updater.migrate(app);
            } catch (RuntimeException ignored) {
            }
            pushState();
        }).start();
        if (savedInstanceState == null) handleIntent(getIntent());

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadDataWithBaseURL(BASE, readAsset("index.html"), "text/html", "utf-8", null);
        }
    }

    private class Bridge {
        @JavascriptInterface
        public void save(String user, String token, boolean autoBuild, String variants, boolean wifiOnly) {
            Settings.save(MainActivity.this, user, token, autoBuild, variants, wifiOnly);
        }

        /** Facts for the page header: app version, last downloaded AAPS, newest AAPS seen. */
        @JavascriptInterface
        public String info() {
            String app = "?";
            try {
                app = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            SharedPreferences p = getSharedPreferences("info", MODE_PRIVATE);
            JSONObject o = new JSONObject();
            try {
                o.put("app", app);
                o.put("lastDl", p.getString("last_dl", ""));
                o.put("lastDlTime", p.getLong("last_dl_time", 0));
                o.put("lastSeen", UpdateCheckJob.lastSeen(MainActivity.this));
            } catch (JSONException ignored) {
            }
            return o.toString();
        }

        /**
         * Gets the user's fork ready (see {@link ForkSetup}). Runs network calls, so the page
         * calls it with a callback: the result goes to window.onForkReady(json).
         */
        @JavascriptInterface
        public void prepareFork(String user, String token) {
            new Thread(() -> {
                String json = ForkSetup.ensure(MainActivity.this, user, token).toJson();
                web.post(() -> web.evaluateJavascript(
                        "window.onForkReady&&window.onForkReady(" + JSONObject.quote(json) + ")", null));
            }).start();
        }

        /**
         * Everything the cards need, from facts on the phone only (fast, no network):
         * the installed version from PackageManager, the saved update state, the last check.
         */
        @JavascriptInterface
        public String state() {
            JSONObject o = new JSONObject();
            try {
                JSONArray apps = new JSONArray();
                for (AppKind k : Updater.selected(MainActivity.this)) {
                    JSONObject c = Updater.card(MainActivity.this, k);
                    c.put("busy", BUSY.contains(k.variant + ":" + c.optString("action")));
                    apps.put(c);
                }
                o.put("apps", apps);
                o.put("latest", UpdateCheckJob.lastSeen(MainActivity.this));
                o.put("notifications", Notify.allowed(MainActivity.this));
                o.put("needPermission", waitPermission);
                o.put("hasChoice", getSharedPreferences("settings", MODE_PRIVATE).contains("variants"));
            } catch (JSONException ignored) {
            }
            return o.toString();
        }

        /**
         * The pink button and the small actions of one card. Work runs in the background;
         * the page gets the new state through window.onNativeState and a message through
         * window.onNativeMsg(variant, text, isError).
         */
        @JavascriptInterface
        public void act(String variant, String action) {
            AppKind k = AppKind.ofVariant(variant);
            if (k == null || action == null) return;
            String key = variant + ":" + action;
            if ("INSTALL".equals(action)) {
                runOnUiThread(() -> install(k));
                return;
            }
            if ("open_install_settings".equals(action)) {
                runOnUiThread(() -> openInstallSettings());
                return;
            }
            if (!BUSY.add(key)) return; // already running: a double tap does nothing
            pushState();
            new Thread(() -> {
                String msg = "";
                boolean err = false;
                try {
                    switch (action) {
                        case "CHECK":
                            if (UpdateCheckJob.check(MainActivity.this)) {
                                Updater.reconcile(MainActivity.this, true);
                                Updater.poll(MainActivity.this);
                            } else {
                                msg = "GitHub teď neodpovídá. Zkontroluj připojení k internetu.";
                                err = true;
                            }
                            break;
                        case "PREPARE":
                            if (Release.of(UpdateCheckJob.lastSeen(MainActivity.this)) == null) {
                                UpdateCheckJob.check(MainActivity.this);
                            }
                            msg = Updater.prepare(MainActivity.this, k, false);
                            err = !msg.isEmpty();
                            break;
                        case "RETRY_DOWNLOAD":
                            Updater.retryDownload(MainActivity.this, k);
                            break;
                        case "once_mobile":
                            Updater.allowMobileOnce(MainActivity.this, k);
                            msg = "Stáhnu jen tuhle aktualizaci přes mobilní data. Nastavení „Jen Wi-Fi“ zůstává.";
                            break;
                        default:
                            break;
                    }
                } catch (RuntimeException e) {
                    msg = "Něco se nepovedlo. Zkus to znovu.";
                    err = true;
                } finally {
                    BUSY.remove(key);
                }
                sendMsg(variant, msg, err);
                pushState();
            }).start();
        }

        /** Polls GitHub for running work (no download, no new build) and checks the ready files. */
        @JavascriptInterface
        public void refresh() {
            if (!BUSY.add("refresh")) return;
            new Thread(() -> {
                try {
                    Updater.reconcile(MainActivity.this, false);
                    Updater.poll(MainActivity.this);
                    Updater.scheduleWork(MainActivity.this);
                } catch (RuntimeException ignored) {
                } finally {
                    BUSY.remove("refresh");
                }
                pushState();
            }).start();
        }

        /** Looks for a new version of this app (network, runs on the bridge thread). Returns JSON. */
        @JavascriptInterface
        public String selfCheck() {
            return SelfUpdate.check(MainActivity.this, false).toString();
        }

        /** Opens the installer for the downloaded new version of this app. */
        @JavascriptInterface
        public void selfInstall() {
            runOnUiThread(() -> {
                if (!SelfUpdate.ready(MainActivity.this)) return;
                if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                    openInstallSettings();
                    return;
                }
                try {
                    startActivity(SelfUpdate.installIntent());
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }

        @JavascriptInterface
        public void clear() {
            Settings.clearToken(MainActivity.this);
        }
    }

    private void pushState() {
        if (web == null) return;
        web.post(() -> web.evaluateJavascript("window.onNativeState&&window.onNativeState()", null));
    }

    private void sendMsg(String variant, String text, boolean err) {
        if (web == null || text == null || text.isEmpty()) return;
        web.post(() -> web.evaluateJavascript("window.onNativeMsg&&window.onNativeMsg("
                + JSONObject.quote(variant) + "," + JSONObject.quote(text) + "," + err + ")", null));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** "Nainstalovat" in the notification opens the app with this intent. */
    private void handleIntent(Intent intent) {
        if (intent == null || !Notify.ACTION_INSTALL.equals(intent.getAction())) return;
        AppKind k = AppKind.ofVariant(intent.getStringExtra(Notify.EXTRA_VARIANT));
        intent.setAction(Intent.ACTION_MAIN); // do not install again after a screen rotation
        if (k != null) install(k);
    }

    /**
     * Opens the system installer for the APK that is already on the phone. Nothing is built
     * or downloaded again. The file is checked once more first; if Android does not allow
     * this app to install apps yet, the page explains which permission is needed.
     */
    private void install(AppKind k) {
        if (!BUSY.add(k.variant + ":INSTALL")) return;
        pushState();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String err = null;
            try {
                Pending p = Updater.load(app, k);
                if (p.phase != Phase.READY) {
                    err = "Aktualizace pro " + k.label + " není připravená.";
                } else {
                    ApkCheck.Result r = ApkCheck.check(app, Updater.apkFile(app, k), k, p.tag, p.apkSize);
                    if (!r.ok) {
                        Updater.reconcile(app, true); // saves the problem, the card offers the next step
                        err = r.error;
                    }
                }
            } catch (RuntimeException e) {
                err = "Soubor nejde přečíst. Stáhni ho znovu.";
            } finally {
                BUSY.remove(k.variant + ":INSTALL");
            }
            final String error = err;
            runOnUiThread(() -> {
                if (error != null) {
                    sendMsg(k.variant, error, true);
                    pushState();
                    return;
                }
                if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                    waitPermission = k.variant;
                    pushState();
                    return;
                }
                waitPermission = "";
                Intent i = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(ApkProvider.apkUri(k.variant), ApkProvider.MIME)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(i);
                } catch (ActivityNotFoundException e) {
                    sendMsg(k.variant, "V telefonu jsem nenašel instalátor aplikací.", true);
                }
                pushState();
            });
        }).start();
    }

    private void openInstallSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
        }
    }

    /**
     * Back from the installer or from Settings: read the real installed versions again.
     * A cancelled install keeps the APK ready; a done install clears it, its notification
     * and its reminder. After the permission was given, the install goes on by itself.
     */
    @Override
    protected void onResume() {
        super.onResume();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            try {
                Updater.reconcile(app, true);
            } catch (RuntimeException ignored) {
            }
            pushState();
            String wait = waitPermission;
            if (!wait.isEmpty() && Build.VERSION.SDK_INT >= 26 && getPackageManager().canRequestPackageInstalls()) {
                AppKind k = AppKind.ofVariant(wait);
                waitPermission = "";
                if (k != null) runOnUiThread(() -> install(k));
            }
        }).start();
    }

    private void openExternal(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            return "<p>Chyba: " + e.getMessage() + "</p>";
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
