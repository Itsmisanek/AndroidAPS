package cz.itsmisanek.aapsbuilder;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Gives the package installer read access to the one downloaded APK. */
public class ApkProvider extends ContentProvider {
    static final String AUTHORITY = "cz.itsmisanek.aapsbuilder.classic.apk";
    static final String MIME = "application/vnd.android.package-archive";

    private static String fileName(String variant) {
        return "aaps-" + variant + ".apk";
    }

    static File apkFile(Context context, String variant) {
        return new File(context.getFilesDir(), fileName(variant));
    }

    static Uri apkUri(String variant) {
        return Uri.parse("content://" + AUTHORITY + "/" + fileName(variant));
    }

    /** Only files named aaps-VARIANT.apk in the app's files folder are served. */
    private File fileFor(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("aaps-[A-Za-z0-9]+\\.apk")) throw new FileNotFoundException();
        return new File(getContext().getFilesDir(), name);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return MIME;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File f = fileFor(uri);
            c.addRow(new Object[]{f.getName(), f.length()});
        } catch (FileNotFoundException ignored) {
        }
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
