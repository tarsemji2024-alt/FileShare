package com.tarsem.fileshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** Local list of files received (over Internet, Wi-Fi or Bluetooth), newest first. */
final class ReceivedStore {
    private static final String FILE = "received_log";
    private static final String KEY = "items";
    private static final int MAX = 100;

    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    static class Entry {
        String name, mime, uri;
        long size, ts;
    }

    private ReceivedStore() { }

    static void addListener(Runnable r) { listeners.add(r); }
    static void removeListener(Runnable r) { listeners.remove(r); }

    static synchronized void add(Context c, String name, String mime, long size, Uri uri) {
        if (uri == null) return;
        try {
            SharedPreferences sp = c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
            JSONArray old = new JSONArray(sp.getString(KEY, "[]"));
            JSONArray out = new JSONArray();
            JSONObject o = new JSONObject();
            o.put("name", name == null ? "file" : name);
            o.put("mime", mime == null ? "" : mime);
            o.put("uri", uri.toString());
            o.put("size", size);
            o.put("ts", System.currentTimeMillis());
            out.put(o);
            for (int i = 0; i < old.length() && out.length() < MAX; i++) out.put(old.get(i));
            sp.edit().putString(KEY, out.toString()).apply();
        } catch (Exception ignored) { }
        for (Runnable r : listeners) r.run();
    }

    static List<Entry> list(Context c) {
        List<Entry> list = new ArrayList<>();
        try {
            SharedPreferences sp = c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
            JSONArray a = new JSONArray(sp.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.name = o.optString("name", "file");
                e.mime = o.optString("mime", "");
                e.uri = o.optString("uri", "");
                e.size = o.optLong("size", 0);
                e.ts = o.optLong("ts", 0);
                list.add(e);
            }
        } catch (Exception ignored) { }
        return list;
    }

    /** "image", "video", "audio" or "doc". */
    static String kind(String name, String mime) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (m.startsWith("image/")) return "image";
        if (m.startsWith("video/")) return "video";
        if (m.startsWith("audio/")) return "audio";
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot >= 0 ? n.substring(dot + 1) : "";
        switch (ext) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp": case "heic":
                return "image";
            case "mp4": case "mkv": case "3gp": case "webm": case "avi": case "mov":
                return "video";
            case "mp3": case "wav": case "m4a": case "aac": case "ogg": case "flac": case "opus":
                return "audio";
            default:
                return "doc";
        }
    }
}
