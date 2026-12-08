package cz.itsmisanek.aapsbuilder;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shows the bundled web app (assets/index.html). The page talks to the GitHub API itself;
 * the token it is given stays in this app's private WebView storage on the phone.
 */
public class MainActivity extends Activity {
    // A fixed https origin, so the page gets its own localStorage and GitHub's CORS accepts it.
    private static final String BASE = "https://aaps-builder.local/";
    private WebView web;
    /** A Google Drive link like https://drive.google.com/drive/folders/ID?usp=sharing. */
    private static final Pattern DRIVE_LINK = Pattern.compile("https://drive\\.google\\.com/\\S+");
    /** Folder link shared to the app before the page was ready; the page takes it via takeDrive(). */
    private volatile String sharedDrive = "";
    /** True when this app opened another screen itself; then onResume keeps the current tab. */
    private boolean keepTab;
    private static final int PICK_FOLDER = 42;
    /** Which folder the picker is for: "" (AAPS) or "Gdh" (GlucoDataHandler). */
    private String pickGroup = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DlState.installCrashLog(this);
        getWindow().setStatusBarColor(Color.parseColor("#1b1e23"));
        getWindow().setNavigationBarColor(Color.parseColor("#1b1e23"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#121417"));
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
        handleShare(getIntent());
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
                // AAPS apps on this phone: name -> version without the flavour ending ("4.0.1").
                JSONObject aaps = new JSONObject();
                String[][] apps = {{"AAPS", "info.nightscout.androidaps"}, {"AAPSClient", "info.nightscout.aapsclient"},
                        {"AAPSClient 2", "info.nightscout.aapsclient2"}, {"PumpControl", "info.nightscout.aapspumpcontrol"}};
                for (String[] a : apps) {
                    try {
                        String v = getPackageManager().getPackageInfo(a[1], 0).versionName;
                        if (v != null) aaps.put(a[0], v.split("-")[0]);
                    } catch (PackageManager.NameNotFoundException ignored) {
                    }
                }
                o.put("aapsInstalled", aaps);
            } catch (JSONException ignored) {
            }
            return o.toString();
        }

        /** Looks for a new version of this app (network, runs on the bridge thread). Returns JSON. */
        @JavascriptInterface
        public String selfCheck() {
            return SelfUpdate.check(MainActivity.this, false).toString();
        }

        /**
         * "Stáhnout" in Přehled, after the page has started the build: waits for these AAPS types
         * of this version and downloads them like the automatic download.
         */
        @JavascriptInterface
        public void aapsWait(String tag, String variants) {
            Set<String> types = new HashSet<>();
            for (String v : variants.split(",")) if (Settings.isVariant(v)) types.add(v);
            if (!types.isEmpty()) DownloadJob.start(MainActivity.this, tag, types);
        }

        /** A file bundled in the app (e.g. aaps-auto-update.yml) as base64, or "" when missing. */
        @JavascriptInterface
        public String asset(String name) {
            try (InputStream in = getAssets().open(name)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
            } catch (IOException e) {
                return "";
            }
        }

        /** GitHub call for the page, in the background; the answer goes to onApi(id, json). */
        @JavascriptInterface
        public void api(String id, String method, String path, String token, String body) {
            new Thread(() -> {
                String json = GitHub.call(method, path, token, body).toString();
                runOnUiThread(() -> {
                    if (web != null) web.evaluateJavascript("window.onApi&&onApi("
                            + JSONObject.quote(id) + "," + JSONObject.quote(json) + ")", null);
                });
            }).start();
        }

        /** The waiting AAPS download for the page: {"tag": "4.0.1", "wifi": true when it waits for Wi-Fi}, or {}. */
        @JavascriptInterface
        public String aapsPending() {
            JSONObject o = new JSONObject();
            String tag = DownloadJob.pending(MainActivity.this);
            try {
                if (tag != null) o.put("tag", tag).put("wifi", DownloadJob.waitsForWifi(MainActivity.this));
            } catch (JSONException ignored) {
            }
            return o.toString();
        }

        /** Same check in the background; the answer goes to the page's onSelfCheck(json). */
        @JavascriptInterface
        public void selfCheckAsync() {
            new Thread(() -> {
                String json = SelfUpdate.check(MainActivity.this, false).toString();
                runOnUiThread(() -> {
                    if (web != null) web.evaluateJavascript(
                            "window.onSelfCheck&&onSelfCheck(" + JSONObject.quote(json) + ")", null);
                });
            }).start();
        }

        /** Opens the installer for the downloaded new version of this app. */
        @JavascriptInterface
        public void selfInstall() {
            runOnUiThread(() -> {
                if (!SelfUpdate.ready(MainActivity.this)) return;
                if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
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

        /** What the downloads are doing (running with progress, interrupted, failed), see DlState.list. */
        @JavascriptInterface
        public String downloads() {
            return DlState.list(MainActivity.this).toString();
        }

        /** "Zkusit znovu": AAPS downloads again in the background, then the page redraws. */
        @JavascriptInterface
        public void aapsRetry() {
            new Thread(() -> {
                DownloadJob.retry(MainActivity.this);
                runOnUiThread(() -> {
                    if (web != null) web.evaluateJavascript("window.showReady&&showReady(true)", null);
                });
            }).start();
        }

        /** Hides a failed or interrupted download in Přehled ("Skrýt"). */
        @JavascriptInterface
        public void dlForget(String key) {
            if (!DlState.running(key)) DlState.done(MainActivity.this, key);
        }

        /** Hides the note that the app fell down. */
        @JavascriptInterface
        public void clearCrash() {
            DlState.clearCrash(MainActivity.this);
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
                if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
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

        /** Opens the share menu for a downloaded watch APK (to send it to the watch). */
        @JavascriptInterface
        public void shareApk(String variant) {
            runOnUiThread(() -> {
                Intent share = DownloadJob.shareIntent(MainActivity.this, variant);
                if (share == null) return;
                try {
                    startActivity(share);
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }

        /** GlucoDataHandler: which APKs to download (gdh, gdh2, gdhWear, gdh2Wear, comma separated). */
        @JavascriptInterface
        public void gdhSave(String kinds) {
            Gdh.saveChosen(MainActivity.this, kinds);
        }

        @JavascriptInterface
        public String gdhKinds() {
            return TextUtils.join(",", Gdh.chosen(MainActivity.this));
        }

        /** GlucoDataHandler: newest release and installed versions; with download=true fetches the APKs. */
        @JavascriptInterface
        public String gdhCheck(boolean download) {
            return Gdh.check(MainActivity.this, false, download).toString();
        }

        /** Same in the background, so the page can show the progress; the answer goes to onGdh(json). */
        @JavascriptInterface
        public void gdhCheckAsync(boolean download) {
            new Thread(() -> {
                String json;
                try {
                    json = Gdh.check(MainActivity.this, false, download).toString();
                } catch (Throwable t) {
                    json = "{\"state\":\"error\"}";
                }
                final String out = json;
                runOnUiThread(() -> {
                    if (web != null) web.evaluateJavascript("window.onGdh&&onGdh(" + JSONObject.quote(out) + ")", null);
                });
            }).start();
        }

        /** Opens the system folder picker; the answer comes in onActivityResult. */
        @JavascriptInterface
        public void pickFolder(String group) {
            runOnUiThread(() -> {
                pickGroup = group;
                keepTab = true; // come back to Nastavení after picking
                try {
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER);
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }

        /** Save folder for the page: {"folder": "Download / AAPS", "picked": true, "auto": false}. */
        @JavascriptInterface
        public String exportInfo(String group) {
            JSONObject o = new JSONObject();
            try {
                o.put("folder", Export.folderName(MainActivity.this, group));
                o.put("picked", Export.folder(MainActivity.this, group) != null);
                o.put("auto", Export.auto(MainActivity.this, group));
            } catch (JSONException ignored) {
            }
            return o.toString();
        }

        @JavascriptInterface
        public void exportAuto(String group, boolean on) {
            Export.setAuto(MainActivity.this, group, on);
        }

        @JavascriptInterface
        public void exportDefault(String group) {
            Export.setFolder(MainActivity.this, group, null);
        }

        /** Copies all ready APKs to the save folder. Returns the count, or -1 when a folder must be picked. */
        @JavascriptInterface
        public int exportReady() {
            return Export.saveAll(MainActivity.this);
        }

        /** Hides the ready list and deletes the downloaded files. */
        @JavascriptInterface
        public void clearReady() {
            DownloadJob.clearReady(MainActivity.this);
        }

        /** Opens Google Disk so the user can find the folder and share or copy its link. */
        @JavascriptInterface
        public void openDrive() {
            runOnUiThread(MainActivity.this::openDriveApp);
        }

        /** A folder link shared to the app before the page was ready, once. */
        @JavascriptInterface
        public String takeDrive() {
            String link = sharedDrive;
            sharedDrive = "";
            return link;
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
        if (web != null) {
            web.evaluateJavascript("window.onAppShown&&onAppShown(" + keepTab + ")", null);
            web.evaluateJavascript("window.showReady&&showReady(true)", null);
        }
        keepTab = false;
        // A waiting AAPS download: try it now instead of waiting for the background job.
        if (DownloadJob.pending(this) != null) {
            new Thread(() -> {
                DownloadJob.runNow(MainActivity.this);
                runOnUiThread(() -> {
                    if (web != null) web.evaluateJavascript("window.showReady&&showReady(true)", null);
                });
            }).start();
        }
    }

    /** Every screen this app opens itself goes through here, so coming back keeps the tab. */
    @Override
    public void startActivity(Intent intent) {
        keepTab = true;
        super.startActivity(intent);
    }

    @Override
    public void startActivity(Intent intent, Bundle options) {
        keepTab = true;
        super.startActivity(intent, options);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_FOLDER || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            Export.setFolder(this, pickGroup, tree);
        } catch (SecurityException ignored) {
        }
        if (web != null) web.evaluateJavascript("window.showExport&&showExport()", null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShare(intent);
    }

    /** "Sdílet" from Google Disk: takes the Drive link from the shared text. */
    private void handleShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String link = driveLink(intent.getStringExtra(Intent.EXTRA_TEXT));
        if (link.isEmpty()) return;
        sharedDrive = link;
        keepTab = true; // the page switches to Nastavení for the shared folder
        if (web != null) web.evaluateJavascript("window.gotDrive&&gotDrive(" + JSONObject.quote(link) + ",true)", null);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Android lets an app read the clipboard only while it has focus. "Kopírovat odkaz" in Disk
        // puts the folder link there; the page offers it only while the user is picking a folder.
        if (!hasFocus || web == null) return;
        String link = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = cm == null ? null : cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence text = clip.getItemAt(0).getText();
                link = driveLink(text == null ? null : text.toString());
            }
        } catch (RuntimeException ignored) {
        }
        if (!link.isEmpty()) web.evaluateJavascript("window.gotDrive&&gotDrive(" + JSONObject.quote(link) + ",false)", null);
    }

    private static String driveLink(String text) {
        if (text == null) return "";
        Matcher m = DRIVE_LINK.matcher(text);
        return m.find() ? m.group() : "";
    }

    /** Opens the Google Drive app (or the web page when the app is missing). */
    private void openDriveApp() {
        Intent app = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.docs");
        try {
            if (app != null) {
                startActivity(app);
                return;
            }
        } catch (ActivityNotFoundException ignored) {
        }
        openExternal(Uri.parse("https://drive.google.com/drive/my-drive"));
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
