package com.siny.mobilebasic.modules;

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
import java.io.IOException;
import java.util.regex.Pattern;

/** Read-only, narrowly scoped bridge for handing a verified staged update to Android's installer. */
public final class StagedUpdateProvider extends ContentProvider {
    static final String AUTHORITY_SUFFIX = ".staged-updates";
    private static final Pattern STAGED_APK = Pattern.compile("(?:update|emergency|rollback)-[0-9]+\\.apk");

    @Override public boolean onCreate() { return getContext() != null; }

    static Uri uriForStagedApk(Context context, File stagedApk) throws IOException {
        File root = stagedUpdateRoot(context).getCanonicalFile();
        File apk = stagedApk.getCanonicalFile();
        if (!root.equals(apk.getParentFile()) || !isAllowedName(apk.getName())
                || !apk.isFile() || apk.length() <= 0 || apk.length() > 256L * 1024L * 1024L) {
            throw new IOException("Only an app-private staged update can be shared with Android");
        }
        return new Uri.Builder().scheme("content")
                .authority(context.getPackageName() + AUTHORITY_SUFFIX)
                .appendPath(apk.getName()).build();
    }

    @Override public String getType(Uri uri) {
        try {
            resolveStagedApk(uri);
            return "application/vnd.android.package-archive";
        } catch (IOException invalid) {
            return null;
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                 String[] selectionArgs, String sortOrder) {
        final File apk;
        try {
            apk = resolveStagedApk(uri);
        } catch (IOException invalid) {
            return null;
        }
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = apk.getName();
            else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = apk.length();
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Staged updates are read-only");
        try {
            return ParcelFileDescriptor.open(resolveStagedApk(uri), ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException invalid) {
            throw new FileNotFoundException("Staged update is unavailable");
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Read-only provider"); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    private File resolveStagedApk(Uri uri) throws IOException {
        Context context = getContext();
        if (context == null || uri == null || !"content".equals(uri.getScheme())
                || !(context.getPackageName() + AUTHORITY_SUFFIX).equals(uri.getAuthority())
                || uri.getPathSegments().size() != 1) {
            throw new IOException("Invalid staged-update URI");
        }
        String name = uri.getLastPathSegment();
        if (name == null || !isAllowedName(name)) throw new IOException("Invalid staged-update name");
        File root = stagedUpdateRoot(context).getCanonicalFile();
        File apk = new File(root, name).getCanonicalFile();
        if (!root.equals(apk.getParentFile()) || !apk.isFile() || apk.length() <= 0
                || apk.length() > 256L * 1024L * 1024L) {
            throw new IOException("Staged update is outside the allowed app-private directory");
        }
        return apk;
    }

    private static boolean isAllowedName(String name) { return STAGED_APK.matcher(name).matches(); }

    private static File stagedUpdateRoot(Context context) {
        return new File(context.getNoBackupFilesDir(), "autoupdate/"
                + com.siny.mobilebasic.AppIdentity.APP_ID);
    }
}
