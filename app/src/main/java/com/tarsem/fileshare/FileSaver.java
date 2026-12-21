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

    public static String getMimeType(String fileName) {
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
        if (mimeType.startsWith("image/")) return "Photos";
        if (mimeType.startsWith("video/")) return "Videos";
        if (mimeType.startsWith("audio/")) return "Audio";
        return "Documents";
    }

    public static Uri saveToFileShareFolder(Context context, File sourceFile, String displayName) throws IOException {
        String mime = getMimeType(displayName);
        String subFolder = getSubFolder(mime);
        String relativePath = Environment.DIRECTORY_DOWNLOADS + "/FileShare/" + subFolder;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, relativePath);
            values.put(MediaStore.Downloads.IS_PENDING, 1);

            Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri itemUri = context.getContentResolver().insert(collection, values);
            if (itemUri == null) throw new IOException("MediaStore insert failed");

            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = context.getContentResolver().openOutputStream(itemUri)) {
                copyStream(in, out);
            }

            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            context.getContentResolver().update(itemUri, values, null, null);
            return itemUri;
        } else {
            File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "FileShare/" + subFolder
            );
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("Folder create failed");
            }
            File outFile = new File(dir, displayName);
            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = new FileOutputStream(outFile)) {
                copyStream(in, out);
            }
            return Uri.fromFile(outFile);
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

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        int len;
        while ((len = in.read(buf)) != -1) {
            out.write(buf, 0, len);
        }
        out.flush();
    }
}
