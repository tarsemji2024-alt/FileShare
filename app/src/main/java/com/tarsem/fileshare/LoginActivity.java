package com.tarsem.fileshare;

import android.content.Intent;
import android.os.Bundle;
import android.util.Patterns;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.FirebaseException;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.PhoneAuthCredential;
import com.google.firebase.auth.PhoneAuthOptions;
import com.google.firebase.auth.PhoneAuthProvider;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Login with mobile number + OTP. The email is stored as the user's ID in the profile. */
public class LoginActivity extends AppCompatActivity {

    private FirebaseAuth auth;
    private String verificationId;
    private PhoneAuthProvider.ForceResendingToken resendToken;
    private String name, email, phone10;
    private boolean busy;

    private EditText etName, etEmail, etPhone, etOtp;
    private View groupDetails, groupOtp;
    private TextView tvOtpInfo;

    private final PhoneAuthProvider.OnVerificationStateChangedCallbacks callbacks =
            new PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                @Override
                public void onVerificationCompleted(PhoneAuthCredential credential) {
                    signIn(credential);   // auto-detected SMS
                }

                @Override
                public void onVerificationFailed(FirebaseException e) {
                    busy = false;
                    Toast.makeText(LoginActivity.this, "OTP नहीं भेज पाए: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }

                @Override
                public void onCodeSent(String id, PhoneAuthProvider.ForceResendingToken token) {
                    busy = false;
                    verificationId = id;
                    resendToken = token;
                    groupDetails.setVisibility(View.GONE);
                    groupOtp.setVisibility(View.VISIBLE);
                    tvOtpInfo.setText("+91 " + phone10 + " पर OTP भेजा गया है");
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        auth = FirebaseAuth.getInstance();
        FirebaseUser cur = auth.getCurrentUser();
        if (cur != null && !Prefs.phone(this).isEmpty()) {
            openMain();
            return;
        }
        if (cur != null) auth.signOut();   // old email-login user: log in again with phone

        setContentView(R.layout.activity_login);
        etName = findViewById(R.id.etName);
        etEmail = findViewById(R.id.etEmail);
        etPhone = findViewById(R.id.etPhone);
        etOtp = findViewById(R.id.etOtp);
        groupDetails = findViewById(R.id.groupDetails);
        groupOtp = findViewById(R.id.groupOtp);
        tvOtpInfo = findViewById(R.id.tvOtpInfo);

        findViewById(R.id.btnSendOtp).setOnClickListener(v -> sendOtp(false));
        findViewById(R.id.btnResend).setOnClickListener(v -> sendOtp(true));
        findViewById(R.id.btnVerify).setOnClickListener(v -> {
            String code = etOtp.getText().toString().trim();
            if (verificationId == null || code.length() != 6) {
                Toast.makeText(this, "6 अंक का OTP डालो", Toast.LENGTH_SHORT).show();
                return;
            }
            signIn(PhoneAuthProvider.getCredential(verificationId, code));
        });
    }

    private void sendOtp(boolean resend) {
        if (busy) return;
        if (!resend) {
            name = etName.getText().toString().trim();
            email = etEmail.getText().toString().trim();
            phone10 = Prefs.last10(etPhone.getText().toString());
        }
        if (name == null || name.isEmpty()) {
            Toast.makeText(this, "नाम डालो", Toast.LENGTH_SHORT).show();
            return;
        }
        if (email == null || !Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            Toast.makeText(this, "सही Email ID डालो", Toast.LENGTH_SHORT).show();
            return;
        }
        if (phone10 == null || phone10.length() != 10) {
            Toast.makeText(this, "10 अंक का मोबाइल नंबर डालो", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        PhoneAuthOptions.Builder b = PhoneAuthOptions.newBuilder(auth)
                .setPhoneNumber("+91" + phone10)
                .setTimeout(60L, TimeUnit.SECONDS)
                .setActivity(this)
                .setCallbacks(callbacks);
        if (resend && resendToken != null) b.setForceResendingToken(resendToken);
        PhoneAuthProvider.verifyPhoneNumber(b.build());
        Toast.makeText(this, "OTP भेज रहे हैं…", Toast.LENGTH_SHORT).show();
    }

    private void signIn(PhoneAuthCredential credential) {
        auth.signInWithCredential(credential)
                .addOnSuccessListener(r -> saveProfileAndOpen())
                .addOnFailureListener(e ->
                        Toast.makeText(this, "OTP गलत है या लॉगिन फेल: " + e.getMessage(), Toast.LENGTH_LONG).show());
    }

    private void saveProfileAndOpen() {
        Prefs.save(this, name, email, phone10);
        FirebaseUser u = auth.getCurrentUser();
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("email", email);
        m.put("phone", phone10);
        if (u != null) m.put("uid", u.getUid());
        m.put("ts", System.currentTimeMillis());
        FirebaseFirestore.getInstance().collection("users").document(phone10)
                .set(m, SetOptions.merge())
                .addOnCompleteListener(t -> {
                    if (!t.isSuccessful()) {
                        Toast.makeText(this, "प्रोफाइल सर्वर पर सेव नहीं हुआ (Firestore rules चेक करो)", Toast.LENGTH_LONG).show();
                    }
                    openMain();
                });
    }

    private void openMain() {
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }
}
