package cz.itsmisanek.aapsbuilder;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies downloaded APKs (they live in the app's private files folder) to a folder the user can see:
 * the folder picked in Nastavení, or by default Download/AAPS Builder. GlucoDataHandler has its own
 * folder (group "Gdh", default Download/GlucoDataHandler); AAPS uses group "".
 */
final class Export {
    private static final String PREFS = "export";
    static final String GDH = "Gdh";

    /** Group of a downloaded APK: "Gdh" for GlucoDataHandler, "" for AAPS. */
    static String group(String variant) {
        return variant.startsWith("gdh") ? GDH : "";
    }

    static String defaultDir(String group) {
        return GDH.equals(group) ? "GlucoDataHandler" : "AAPS Builder";
    }

    private Export() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The picked folder (a document tree), or null for the default Download/AAPS Builder. */
    static Uri folder(Context c, String group) {
        String s = prefs(c).getString("tree" + group, "");
        return s.isEmpty() ? null : Uri.parse(s);
    }

    static void setFolder(Context c, String group, Uri tree) {
        prefs(c).edit().putString("tree" + group, tree == null ? "" : tree.toString()).apply();
    }

    static boolean auto(Context c, String group) {
        return prefs(c).getBoolean("auto" + group, false);
    }

    static void setAuto(Context c, String group, boolean on) {
        prefs(c).edit().putBoolean("auto" + group, on).apply();
    }

    /** Folder name for the page, e.g. "Download/AAPS" or the default. */
    static String folderName(Context c, String group) {
        Uri tree = folder(c, group);
        if (tree == null) return "Stažené soubory / " + defaultDir(group);
        String id = DocumentsContract.getTreeDocumentId(tree);
        // Phone storage: the id is "primary:Download/AAPS", so show the path.
        if ("com.android.externalstorage.documents".equals(tree.getAuthority())) {
            int colon = id.indexOf(':');
            String path = colon >= 0 ? id.substring(colon + 1) : id;
            return path.isEmpty() ? "hlavní složka telefonu" : path.replace("/", " / ");
        }
        // Other places (e.g. Google Disk) have unreadable ids: ask for the folder's own name.
        String where = "Google Disk".equals(appLabel(tree)) ? "Google Disk / " : "";
        try (Cursor cur = c.getContentResolver().query(DocumentsContract.buildDocumentUriUsingTree(tree, id),
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && cur.getString(0) != null) return where + cur.getString(0);
        } catch (RuntimeException ignored) {
        }
        return "vybraná složka";
    }

    private static String appLabel(Uri tree) {
        String a = tree.getAuthority();
        return a != null && a.startsWith("com.google.android.apps.docs") ? "Google Disk" : "";
    }

    /** A readable file name, e.g. "GDH-Second-hodinky-2.5.apk" or "AAPS-fullRelease-4.0.1.apk". */
    static String fileName(String variant, String tag) {
        boolean wear = variant.endsWith(Settings.WEAR_SUFFIX);
        String base = wear ? variant.substring(0, variant.length() - Settings.WEAR_SUFFIX.length()) : variant;
        String name;
        switch (base) {
            case "gdh":
                name = "GDH";
                break;
            case "gdh2":
                name = "GDH-Second";
                break;
            default:
                name = "AAPS-" + base;
        }
        return (name + (wear ? "-hodinky" : "") + "-" + tag + ".apk").replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** Copies all ready APKs. Returns how many were saved, or -1 when no folder can be used. */
    static int saveAll(Context c) {
        JSONArray list = DownloadJob.readyList(c);
        int n = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.optJSONObject(i);
            int one = save(c, r.optString("variant"), r.optString("tag"));
            if (one < 0) return -1;
            n += one;
        }
        return n;
    }

    /** Copies one downloaded APK. Returns 1 when saved, 0 on error, -1 when no folder can be used. */
    static int save(Context c, String variant, String tag) {
        File src = ApkProvider.apkFile(c, variant);
        if (!src.isFile()) return 0;
        String name = fileName(variant, tag);
        ContentResolver cr = c.getContentResolver();
        String group = group(variant);
        Uri target;
        try {
            Uri tree = folder(c, group);
            if (tree != null) {
                Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
                target = DocumentsContract.createDocument(cr, parent, ApkProvider.MIME, name);
            } else if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, ApkProvider.MIME);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + defaultDir(group));
                target = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            } else {
                return -1; // Android 8 and 9: the user must pick a folder first
            }
            if (target == null) return 0;
            try (InputStream in = new FileInputStream(src); OutputStream out = cr.openOutputStream(target)) {
                if (out == null) return 0;
                byte[] buf = new byte[65536];
                int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            }
            return 1;
        } catch (Exception e) {
            return 0;
        }
    }

    /** After a download: copy it too when the user turned this on. Never fails the download. */
    static void afterDownload(Context c, String variant, String tag) {
        if (!auto(c, group(variant))) return;
        try {
            save(c, variant, tag);
        } catch (RuntimeException ignored) {
        }
    }
}
