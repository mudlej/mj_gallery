package com.mudlej.mjgallery;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;

public final class EditImportTestProvider extends ContentProvider {
    static final String HUGE = "huge.jpg";
    static final String STALL = "stall.jpg";
    static final int HUGE_MIB = 257;
    private static final byte[] JPEG_HEAD = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0,
        0, 1, 0, 1, 0, 0};

    @Override public boolean onCreate() {
        return true;
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return null;
        if (name.endsWith(".jpg")) return "image/jpeg";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".mp4")) return "video/mp4";
        if (name.endsWith(".png")) return "image/png";
        return null;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String[] columns = projection != null ? projection : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = name(uri.getLastPathSegment());
            else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = HUGE.equals(uri.getLastPathSegment()) ? 1000L : null;
        }
        cursor.addRow(row);
        return cursor;
    }

    private static String name(String file) {
        if ("photo.jpg".equals(file)) return "../../shared_prefs/‮evil\u0000photo.jpg.exe";
        if ("anim.gif".equals(file)) return ".hidden.gif";
        if ("clip.mp4".equals(file)) return "CON";
        return file;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || name.contains("/") || name.startsWith(".")) throw new FileNotFoundException(String.valueOf(uri));
        if (mode.contains("w")) return ParcelFileDescriptor.open(file(name), ParcelFileDescriptor.MODE_WRITE_ONLY
            | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
        if (!"r".equals(mode)) throw new SecurityException("read only");
        if (HUGE.equals(name)) return pipe(false);
        if (STALL.equals(name)) return pipe(true);
        File file = file(name);
        if (!file.isFile()) throw new FileNotFoundException(String.valueOf(uri));
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private File file(String name) {
        return new File(getContext().getCacheDir(), "edit-import-" + name);
    }

    private ParcelFileDescriptor pipe(boolean stall) throws FileNotFoundException {
        final ParcelFileDescriptor[] ends;
        try {
            ends = ParcelFileDescriptor.createPipe();
        } catch (IOException failure) {
            throw new FileNotFoundException(failure.getMessage());
        }
        Thread writer = new Thread(() -> {
            try (FileOutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(ends[1])) {
                output.write(JPEG_HEAD);
                if (stall) {
                    output.write(new byte[2048]);
                    output.flush();
                    while (true) Thread.sleep(1_000);
                }
                byte[] block = new byte[1 << 20];
                for (int i = 0; i < HUGE_MIB; i++) output.write(block);
            } catch (IOException | InterruptedException ignored) {
            }
        }, "edit-import-provider");
        writer.setDaemon(true);
        writer.start();
        return ends[0];
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
