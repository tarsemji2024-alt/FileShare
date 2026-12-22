package com.tarsem.fileshare;

import android.content.Context;
import android.content.SharedPreferences;

/** Small helper for the logged-in user's profile (stored locally). */
final class Prefs {
    private static final String FILE = "fileshare_profile";

    private Prefs() { }

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** Keeps only the last 10 digits of any phone number. */
    static String last10(String raw) {
        if (raw == null) return "";
        String d = raw.replaceAll("[^0-9]", "");
        if (d.length() > 10) d = d.substring(d.length() - 10);
        return d;
    }

    static String phone(Context c) { return sp(c).getString("phone", ""); }
    static String name(Context c) { return sp(c).getString("name", ""); }
    static String email(Context c) { return sp(c).getString("email", ""); }

    static String village(Context c) { return sp(c).getString("village", ""); }
    static String photo(Context c) { return sp(c).getString("photo", ""); }

    static void saveExtra(Context c, String village, String photoB64) {
        sp(c).edit().putString("village", village == null ? "" : village)
                .putString("photo", photoB64 == null ? "" : photoB64).apply();
    }

    static void save(Context c, String name, String email, String phone) {
        sp(c).edit().putString("name", name).putString("email", email).putString("phone", phone).apply();
    }
}
