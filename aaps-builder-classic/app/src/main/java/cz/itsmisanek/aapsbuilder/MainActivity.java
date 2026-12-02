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
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Shows the bundled web app (assets/index.html). The page talks to the GitHub API itself;
 * the token it is given stays in this app's private WebView storage on the phone.
 */
public class MainActivity extends Activity {
    // A fixed https origin, so the page gets its own localStorage and GitHub's CORS accepts it.
    private static final String BASE = "https://aaps-builder.local/";
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#2a1640"));
        getWindow().setNavigationBarColor(Color.parseColor("#2a1640"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#170d22"));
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
                if (!getPackageManager().canRequestPackageInstalls()) {
                    // First the user must allow this app to install apps.
                    openExternalSettings();
                    return;
                }
                try {
                    startActivity(SelfUpdate.installIntent());
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }

        /** Downloaded AAPS APKs that wait for install, as JSON (see DownloadJob.readyList). */
        @JavascriptInterface
        public String readyList() {
            return DownloadJob.readyList(MainActivity.this).toString();
        }

        /** Opens the installer for one downloaded AAPS variant. */
        @JavascriptInterface
        public void installApk(String variant) {
            runOnUiThread(() -> {
                Intent install = DownloadJob.installIntent(MainActivity.this, variant);
                if (install == null) return;
                if (!getPackageManager().canRequestPackageInstalls()) {
                    // First the user must allow this app to install apps.
                    openExternalSettings();
                    return;
                }
                try {
                    startActivity(install);
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }

        /** Hides the ready list and deletes the downloaded files. */
        @JavascriptInterface
        public void clearReady() {
            DownloadJob.clearReady(MainActivity.this);
        }

        @JavascriptInterface
        public void clear() {
            Settings.clearToken(MainActivity.this);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A download may have finished while the app was in the background.
        if (web != null) web.evaluateJavascript("window.showReady&&showReady(true)", null);
    }

    private void openExternalSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException ignored) {
        }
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
