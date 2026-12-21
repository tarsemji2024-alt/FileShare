package com.tarsem.fileshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public class ProfileHelper {

    private static final String PREF_NAME = "fileshare_profile";
    private static final String KEY_PHOTO_PATH = "profile_photo_path";
    private static final String KEY_PHONE = "profile_phone";

    public static String saveProfilePhotoLocally(Context context, Uri imageUri) {
        try {
            File dir = new File(context.getFilesDir(), "profile");
            if (!dir.exists()) dir.mkdirs();
            File dest = new File(dir, "avatar.jpg");
            try (InputStream in = context.getContentResolver().openInputStream(imageUri);
                 FileOutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[4096];
                int len;
                while ((len = in.read(buf)) != -1) {
                    out.write(buf, 0, len);
                }
            }
            SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_PHOTO_PATH, dest.getAbsolutePath()).apply();
            return dest.getAbsolutePath();
        } catch (Exception e) {
            Toast.makeText(context, "फोटो सेव नहीं हुई: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            return null;
        }
    }

    public static File getSavedProfilePhoto(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String path = prefs.getString(KEY_PHOTO_PATH, null);
        if (path == null) return null;
        File f = new File(path);
        return f.exists() ? f : null;
    }

    public static void savePhoneNumber(Context context, String phone) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_PHONE, phone).apply();
    }

    public static String getPhoneNumber(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return prefs.getString(KEY_PHONE, "");
    }

    public static void sendPasswordResetEmail(Context context, String email) {
        if (email == null || email.trim().isEmpty()) {
            Toast.makeText(context, "कृपया अपना ईमेल दर्ज करें", Toast.LENGTH_SHORT).show();
            return;
        }
        FirebaseAuth.getInstance()
                .sendPasswordResetEmail(email.trim())
                .addOnSuccessListener(unused ->
                        Toast.makeText(context, "पासवर्ड रिसेट लिंक आपके ईमेल पर भेज दिया गया है।", Toast.LENGTH_LONG).show())
                .addOnFailureListener(e ->
                        Toast.makeText(context, "त्रुटि: " + e.getMessage(), Toast.LENGTH_LONG).show());
    }

    public static void sendResetForCurrentUser(Context context) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null && user.getEmail() != null) {
            sendPasswordResetEmail(context, user.getEmail());
        } else {
            Toast.makeText(context, "ईमेल लॉगिन उपलब्ध नहीं है, कृपया लॉगिन स्क्रीन से रिसेट करें।", Toast.LENGTH_SHORT).show();
        }
    }
}
