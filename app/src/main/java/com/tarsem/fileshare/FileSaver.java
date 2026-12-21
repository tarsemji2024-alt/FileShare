package com.tarsem.fileshare;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

public class FileSaver {

    public final OutputStream out;
    public final Uri uri;
    public final File fallbackFile;
    private final Context context;
    private final ContentValues pendingValues;
    private final boolean useMediaStore;

    private FileSaver(Context context, OutputStream out, Uri uri, File fallbackFile,
                      ContentValues pendingValues, boolean useMediaStore) {
        this.context = context.getApplicationContext();
        this.out = out;
        this.uri = uri;
        this.fallbackFile = fallbackFile;
        this.pendingValues = pendingValues;
        this.useMediaStore = useMediaStore;
    }

    public static String getMimeType(String fileName) {
        if (fileName == null) return "*/*";
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0) {
            ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        }
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null) return mime;
        if (ext.equals("mp3") || ext.equals("wav") || ext.equals("m4a") || ext.equals("ogg")) return "audio/*";
        if (ext.equals("mp4") || ext.equals("mkv") || ext.equals("3gp")) return "video/*";
        if (ext.equals("jpg") || ext.equals("jpeg") || ext.equals("png") || ext.equals("webp")) return "image/*";
        if (ext.equals("pdf")) return "application/pdf";
        return "*/*";
    }

    public static String getSubFolder(String mimeType) {
        if (mimeType == null) return "Documents";
        if (mimeType.startsWith("image/")) return "Photos";
        if (mimeType.startsWith("video/")) return "Videos";
        if (mimeType.startsWith("audio/")) return "Audio";
        return "Documents";
    }

    public static FileSaver open(Context context, String displayName, String mimeType) throws IOException {
        String safeName = (displayName == null || displayName.trim().isEmpty())
                ? ("file_" + System.currentTimeMillis())
                : displayName.trim();
        String mime = (mimeType == null || mimeType.trim().isEmpty() || "*/*".equals(mimeType))
                ? getMimeType(safeName)
                : mimeType;
        String subFolder = getSubFolder(mime);
        String relativePath = Environment.DIRECTORY_DOWNLOADS + "/FileShare/" + subFolder;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, relativePath);
            values.put(MediaStore.Downloads.IS_PENDING, 1);

            Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri itemUri = context.getContentResolver().insert(collection, values);
            if (itemUri == null) {
                throw new IOException("MediaStore insert failed for " + safeName);
            }
            OutputStream stream = context.getContentResolver().openOutputStream(itemUri);
            if (stream == null) {
                context.getContentResolver().delete(itemUri, null, null);
                throw new IOException("openOutputStream returned null for " + safeName);
            }
            return new FileSaver(context, stream, itemUri, null, values, true);
        } else {
            File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "FileShare/" + subFolder
            );
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("Failed to create directory: " + dir.getAbsolutePath());
            }
            File outFile = new File(dir, safeName);
            FileOutputStream fos = new FileOutputStream(outFile);
            return new FileSaver(context, fos, Uri.fromFile(outFile), outFile, null, false);
        }
    }

    public void finish(boolean success) {
        try {
            out.flush();
        } catch (Exception ignored) {
        }
        try {
            out.close();
        } catch (Exception ignored) {
        }

        if (useMediaStore && uri != null) {
            try {
                if (success) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    context.getContentResolver().update(uri, values, null, null);
                } else {
                    context.getContentResolver().delete(uri, null, null);
                }
            } catch (Exception ignored) {
            }
        } else if (!success && fallbackFile != null && fallbackFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            fallbackFile.delete();
        }
    }

    public static Uri saveToFileShareFolder(Context context, File sourceFile, String displayName) throws IOException {
        String mime = getMimeType(displayName);
        FileSaver saver = open(context, displayName, mime);
        boolean ok = false;
        try {
            try (InputStream in = new FileInputStream(sourceFile)) {
                byte[] buf = new byte[8192];
                int len;
                while ((len = in.read(buf)) != -1) {
                    saver.out.write(buf, 0, len);
                }
            }
            ok = true;
            return saver.uri;
        } finally {
            saver.finish(ok);
        }
    }

    public static void openFileWithChooser(Context context, Uri fileUri, String fileName) {
        String mime = getMimeType(fileName);
        Uri contentUri = fileUri;
        if ("file".equals(fileUri.getScheme()) && fileUri.getPath() != null) {
            File f = new File(fileUri.getPath());
            contentUri = FileProvider.getUriForFile(
                    context,
                    context.getPackageName() + ".fileprovider",
                    f
            );
        }

        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(contentUri, mime);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        Intent chooser = Intent.createChooser(intent, "किस ऐप में खोलें?");
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(chooser);
    }
}
