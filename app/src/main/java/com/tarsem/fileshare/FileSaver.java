package com.tarsem.fileshare;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Saves a received file into Downloads/FileShare. */
final class FileSaver {
    final OutputStream out;
    private final Uri uri;
    private final File file;
    private final ContentResolver cr;

    private FileSaver(OutputStream out, Uri uri, File file, ContentResolver cr) {
        this.out = out;
        this.uri = uri;
        this.file = file;
        this.cr = cr;
    }

    static String clean(String raw) {
        String n = raw == null ? "" : raw.trim();
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (n.isEmpty()) n = "file_" + System.currentTimeMillis();
        return n;
    }

    static FileSaver open(Context ctx, String rawName, String mime) throws IOException {
        String name = clean(rawName);
        if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
        ContentResolver cr = ctx.getContentResolver();

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FileShare");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new IOException("MediaStore insert failed");
            OutputStream o = cr.openOutputStream(u);
            if (o == null) throw new IOException("openOutputStream failed");
            return new FileSaver(o, u, null, cr);
        }

        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FileShare");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create folder");
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        File f = new File(dir, name);
        int i = 1;
        while (f.exists()) {
            f = new File(dir, base + " (" + i + ")" + ext);
            i++;
        }
        return new FileSaver(new FileOutputStream(f), null, f, cr);
    }

    void finish(boolean ok) {
        try { out.flush(); } catch (IOException ignored) { }
        try { out.close(); } catch (IOException ignored) { }
        if (uri != null) {
            try {
                if (ok) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(uri, v, null, null);
                } else {
                    cr.delete(uri, null, null);
                }
            } catch (Exception ignored) { }
        } else if (file != null && !ok) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }
}
