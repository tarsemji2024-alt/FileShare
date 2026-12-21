package com.tarsem.fileshare;

import android.net.Uri;

public class FileItem {
    public final Uri uri;
    public final String name;
    public final long size;
    public final String mime;

    public FileItem(Uri uri, String name, long size, String mime) {
        this.uri = uri;
        this.name = name;
        this.size = size;
        this.mime = mime == null ? "" : mime;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb);
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0);
    }
}
