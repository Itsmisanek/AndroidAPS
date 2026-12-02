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
         * The one big button: the page has started "AAPS Auto Update" for this version,
         * so wait for its APKs and offer them for install (same as the automatic path).
         */
        @JavascriptInterface
        public void startDownload(String tag) {
            if (tag != null && tag.matches("[0-9][0-9.]*")) DownloadJob.start(MainActivity.this, tag);
        }

        @JavascriptInterface
        public void clear() {
            Settings.clearToken(MainActivity.this);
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
