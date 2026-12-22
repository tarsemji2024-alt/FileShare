package com.tarsem.fileshare;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Patterns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Email + password login (the email proves who you are).
 * One email can hold many profiles, each with its own name and mobile number.
 */
public class LoginActivity extends AppCompatActivity {

    public static final String EXTRA_PICKER = "picker";

    private FirebaseAuth auth;
    private FirebaseFirestore db;
    private boolean register = false;
    private boolean busy;

    private EditText etEmail, etPassword, etName, etPhone, etVillage;
    private ImageView imgPick;
    private String pickedPhotoB64;

    private final ActivityResultLauncher<String> photoPicker =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri == null) return;
                Bitmap bm = ImageUtil.decodeSquare(this, uri, 200);
                if (bm == null) { toast("फोटो नहीं खुली"); return; }
                pickedPhotoB64 = ImageUtil.toBase64(bm);
                imgPick.setPadding(0, 0, 0, 0);
                imgPick.setImageBitmap(bm);
            });
    private TextView btnLogin, btnToggle;
    private View groupDetails, groupProfiles;
    private LinearLayout llProfiles;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        auth = FirebaseAuth.getInstance();
        db = FirebaseFirestore.getInstance();
        boolean picker = getIntent().getBooleanExtra(EXTRA_PICKER, false);
        FirebaseUser cur = auth.getCurrentUser();
        if (cur != null && !picker && !Prefs.phone(this).isEmpty()) {
            openMain();
            return;
        }

        setContentView(R.layout.activity_login);
        etEmail = findViewById(R.id.etEmail);
        etPassword = findViewById(R.id.etPassword);
        etName = findViewById(R.id.etName);
        etPhone = findViewById(R.id.etPhone);
        etVillage = findViewById(R.id.etVillage);
        imgPick = findViewById(R.id.imgPick);
        imgPick.setOnClickListener(v -> photoPicker.launch("image/*"));
        findViewById(R.id.btnForgot).setOnClickListener(v ->
                ProfileHelper.sendPasswordResetEmail(this, etEmail.getText().toString()));
        btnLogin = findViewById(R.id.btnLogin);
        btnToggle = findViewById(R.id.btnToggle);
        groupDetails = findViewById(R.id.groupDetails);
        groupProfiles = findViewById(R.id.groupProfiles);
        llProfiles = findViewById(R.id.llProfiles);

        btnLogin.setOnClickListener(v -> submit());
        btnToggle.setOnClickListener(v -> {
            register = !register;
            btnLogin.setText(register ? "अकाउंट बनाओ" : "लॉगिन");
            btnToggle.setText(register ? "पहले से अकाउंट है? लॉगिन करो" : "नया अकाउंट बनाओ");
        });
        findViewById(R.id.btnAddProfile).setOnClickListener(v -> addProfile());
        findViewById(R.id.btnLogout).setOnClickListener(v -> {
            stopService(new Intent(this, TransferService.class));
            auth.signOut();
            Prefs.save(this, "", "", "");
            groupProfiles.setVisibility(View.GONE);
            groupDetails.setVisibility(View.VISIBLE);
        });

        if (cur != null) showProfiles();
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }

    // ------------------------------------------------------------ step 1: email + password

    private void submit() {
        if (busy) return;
        String email = etEmail.getText().toString().trim();
        String pass = etPassword.getText().toString();
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) { toast("सही Email ID डालो"); return; }
        if (pass.length() < 6) { toast("पासवर्ड कम से कम 6 अक्षर का हो"); return; }
        busy = true;
        if (register) {
            auth.createUserWithEmailAndPassword(email, pass)
                    .addOnSuccessListener(r -> { busy = false; showProfiles(); })
                    .addOnFailureListener(e -> { busy = false; toast("अकाउंट नहीं बना: " + e.getMessage()); });
        } else {
            auth.signInWithEmailAndPassword(email, pass)
                    .addOnSuccessListener(r -> { busy = false; showProfiles(); })
                    .addOnFailureListener(e -> { busy = false; toast("लॉगिन फेल: " + e.getMessage()); });
        }
    }

    // ------------------------------------------------------------ step 2: choose / add profile

    @SuppressWarnings("unchecked")
    private void showProfiles() {
        FirebaseUser u = auth.getCurrentUser();
        if (u == null) return;
        groupDetails.setVisibility(View.GONE);
        groupProfiles.setVisibility(View.VISIBLE);
        llProfiles.removeAllViews();
        ((TextView) findViewById(R.id.tvAccountEmail)).setText("Email ID: " + (u.getEmail() == null ? "" : u.getEmail()));

        db.collection("uids").document(u.getUid()).get().addOnSuccessListener(link -> {
            List<String> phones = new ArrayList<>();
            Object o = link.get("phones");
            if (o instanceof List) {
                for (Object x : (List<Object>) o) if (x != null) phones.add(x.toString());
            }
            for (String p : phones) {
                db.collection("users").document(p).get().addOnSuccessListener(d -> {
                    String name = d.getString("name");
                    addProfileRow(name == null ? p : name, p, d.getString("village"), d.getString("photo"));
                });
            }
        }).addOnFailureListener(e -> toast("प्रोफाइल लिस्ट नहीं मिली: " + e.getMessage()));
    }

    private void addProfileRow(String name, String phone, String village, String photo) {
        TextView row = new TextView(this);
        row.setText("👤  " + name + "  •  " + phone);
        row.setTextColor(Color.WHITE);
        row.setTextSize(15);
        row.setPadding(dp(14), dp(14), dp(14), dp(14));
        row.setBackgroundResource(R.drawable.bg_row_violet);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        row.setOnClickListener(v -> choose(name, phone, village, photo));
        llProfiles.addView(row);
    }

    private void choose(String name, String phone, String village, String photo) {
        FirebaseUser u = auth.getCurrentUser();
        String email = u == null || u.getEmail() == null ? "" : u.getEmail();
        stopService(new Intent(this, TransferService.class));   // restart service for the new profile
        Prefs.save(this, name, email, phone);
        Prefs.saveExtra(this, village, photo);
        openMain();
    }

    private void addProfile() {
        if (busy) return;
        FirebaseUser u = auth.getCurrentUser();
        if (u == null) return;
        String name = etName.getText().toString().trim();
        String phone = Prefs.last10(etPhone.getText().toString());
        String village = etVillage.getText().toString().trim();
        if (name.isEmpty()) { toast("नाम डालो"); return; }
        if (phone.length() != 10) { toast("10 अंक का मोबाइल नंबर डालो"); return; }
        String email = u.getEmail() == null ? "" : u.getEmail();
        busy = true;

        Map<String, Object> user = new HashMap<>();
        user.put("name", name);
        user.put("email", email);
        user.put("phone", phone);
        user.put("uid", u.getUid());
        user.put("village", village);
        if (pickedPhotoB64 != null) user.put("photo", pickedPhotoB64);
        user.put("ts", System.currentTimeMillis());
        Map<String, Object> link = new HashMap<>();
        link.put("phones", FieldValue.arrayUnion(phone));

        WriteBatch batch = db.batch();
        batch.set(db.collection("users").document(phone), user, SetOptions.merge());
        batch.set(db.collection("uids").document(u.getUid()), link, SetOptions.merge());
        batch.commit().addOnSuccessListener(x -> {
            busy = false;
            choose(name, phone, village, pickedPhotoB64);
        }).addOnFailureListener(e -> {
            busy = false;
            toast("प्रोफाइल नहीं बना — यह नंबर किसी और Email के पास हो सकता है। " + e.getMessage());
        });
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void openMain() {
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }
}
