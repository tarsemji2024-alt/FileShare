package com.tarsem.fileshare;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;
import com.tarsem.fileshare.databinding.ActivityMainBinding;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends AppCompatActivity {

    private static final String M_NONE = "";
    private static final String M_WIFI = "WIFI";
    private static final String M_BT = "BLUETOOTH";

    private static final int R_NONE = 0;
    private static final int R_SEND = 1;
    private static final int R_RECEIVE = 2;

    private static final int A_NONE = 0;
    private static final int A_SCAN = 1;
    private static final int A_DISCOVER = 2;
    private static final int A_PICK = 3;

    private ActivityMainBinding b;
    private String mode = M_NONE;
    private int role = R_NONE;
    private int actionKind = A_NONE;
    private boolean contactsExpanded = false;
    private boolean nearbyConnected = false;
    private boolean basicDone = false;
    private String searchError;
    private int totalDevice;
    private boolean receivedExpanded = false;

    private String me;
    private FirebaseFirestore db;
    private ContactAdapter contactAdapter;
    private ReceivedAdapter receivedAdapter;
    private NearbyHelper nearby;
    private Runnable pendingAfterPerms;
    private Runnable pendingWifi;
    private boolean hotspotChosen;
    private Runnable pendingBt;

    // profile edit dialog
    private ImageView dlgPhoto;
    private String dlgPhotoB64;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private final Runnable receivedListener = () -> runOnUiThread(this::refreshReceived);

    // ---------------------------------------------------------------- launchers

    private final ActivityResultLauncher<String[]> basicPerms =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), r -> {
                basicDone = true;
                ensureContacts();
            });

    private final ActivityResultLauncher<String> contactsPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) loadContacts(); else showContactsMessage(getString(R.string.contacts_permission_needed));
            });

    private final ActivityResultLauncher<String[]> nearbyPerms =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), r -> {
                boolean all = true;
                for (Boolean v : r.values()) if (v == null || !v) all = false;
                Runnable run = pendingAfterPerms;
                pendingAfterPerms = null;
                if (all && run != null) run.run();
                else Toast.makeText(this, "Wi-Fi/Bluetooth permission चाहिए", Toast.LENGTH_LONG).show();
            });

    private final ActivityResultLauncher<Intent> btEnable =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                Runnable x = pendingBt;
                pendingBt = null;
                if (r.getResultCode() == RESULT_OK && x != null) x.run();
                else Toast.makeText(this, "ब्लूटूथ चालू करना ज़रूरी है", Toast.LENGTH_LONG).show();
            });

    private final ActivityResultLauncher<String[]> filePicker =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris == null || uris.isEmpty()) return;
                onFilesPicked(uris);
            });

    private final ActivityResultLauncher<ScanOptions> scanLauncher =
            registerForActivityResult(new ScanContract(), result -> {
                String c = result.getContents();
                if (c == null) return;
                handleQr(c);
            });

    private final ActivityResultLauncher<String> photoPicker =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri == null) return;
                Bitmap bm = ImageUtil.decodeSquare(this, uri, 200);
                if (bm == null) {
                    Toast.makeText(this, "फोटो नहीं खुली", Toast.LENGTH_SHORT).show();
                    return;
                }
                dlgPhotoB64 = ImageUtil.toBase64(bm);
                if (dlgPhoto != null) {
                    dlgPhoto.setPadding(0, 0, 0, 0);
                    dlgPhoto.setImageBitmap(bm);
                }
            });

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        me = Prefs.phone(this);
        if (me.isEmpty()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        db = FirebaseFirestore.getInstance();

        contactAdapter = new ContactAdapter(this::openChat);
        b.rvContacts.setLayoutManager(new LinearLayoutManager(this));
        b.rvContacts.setAdapter(contactAdapter);

        receivedAdapter = new ReceivedAdapter(this::openReceived);
        b.rvReceived.setLayoutManager(new LinearLayoutManager(this));
        b.rvReceived.setAdapter(receivedAdapter);

        nearby = new NearbyHelper(this, nearbyListener);

        b.profileCard.setOnClickListener(v -> showEditProfileDialog());
        loadProfilePrefs();
        syncProfile();

        b.rowWifi.setOnClickListener(v -> selectMode(M_WIFI));
        b.rowBt.setOnClickListener(v -> selectMode(M_BT));
        b.rowInternet.setOnClickListener(v -> openInternetContacts());
        b.btnInternetContacts.setOnClickListener(v -> openInternetContacts());
        b.rowTrack.setOnClickListener(v -> showTrackTab());
        b.btnReceivedHeader.setOnClickListener(v -> toggleReceivedFiles());
        b.btnRoleSend.setOnClickListener(v -> selectRole(R_SEND));
        b.btnRoleReceive.setOnClickListener(v -> selectRole(R_RECEIVE));
        b.btnNearbyAction.setOnClickListener(v -> onNearbyActionClicked());

        b.etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void afterTextChanged(Editable s) {
                boolean searching = s.length() > 0;
                contactAdapter.setQuery(s.toString());
                if (searching) applyExpanded(true);
                else applyExpanded(contactsExpanded);
                updateContactsEmptyState();
            }
        });
        b.btnShowAllContacts.setOnClickListener(v -> {
            contactsExpanded = !contactsExpanded;
            applyExpanded(contactsExpanded);
        });
        b.tvContactsEmpty.setOnClickListener(v -> ensureContacts());

        // phone = server: keep the transfer service running (Internet works automatically)
        ContextCompat.startForegroundService(this, new Intent(this, TransferService.class));

        selectMode(M_NONE);
        refreshReceived();
        requestBasicPermissions();
    }

    @Override
    protected void onStart() {
        super.onStart();
        ReceivedStore.addListener(receivedListener);
        if (receivedAdapter != null) refreshReceived();
    }

    @Override
    protected void onStop() {
        super.onStop();
        ReceivedStore.removeListener(receivedListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // came back from Wi-Fi / hotspot settings
        if (pendingWifi != null && (isWifiOn() || hotspotChosen)) {
            Runnable r = pendingWifi;
            pendingWifi = null;
            hotspotChosen = false;
            r.run();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (nearby != null) nearby.stopAll();
        io.shutdownNow();
    }

    private void requestBasicPermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (need.isEmpty()) {
            basicDone = true;
            ensureContacts();
        } else {
            basicPerms.launch(need.toArray(new String[0]));
        }
    }

    // ---------------------------------------------------------------- profile

    private void loadProfilePrefs() {
        String name = Prefs.name(this);
        b.tvName.setText(name.isEmpty() ? "Tarsem Jakhad" : name);
        b.tvPhone.setText("+91 " + Prefs.phone(this));
        b.tvEmail.setText(Prefs.email(this));
        String v = Prefs.village(this);
        b.tvVillage.setText(v.isEmpty() ? "गाँव जोड़ो (प्रोफाइल दबाओ)" : v);
        Bitmap bm = ImageUtil.fromBase64(Prefs.photo(this));
        if (bm != null) {
            b.imgProfile.setPadding(0, 0, 0, 0);
            b.imgProfile.setImageBitmap(bm);
        }
    }

    /** Keeps the profile in Firestore (so contacts see it); also restores photo/village on a fresh install. */
    private void syncProfile() {
        FirebaseUser fu = FirebaseAuth.getInstance().getCurrentUser();
        if (fu == null) return;
        db.collection("users").document(me).get().addOnSuccessListener(d -> {
            if (d.exists()) {
                String village = d.getString("village");
                String photo = d.getString("photo");
                String name = d.getString("name");
                Prefs.saveExtra(this, village == null ? Prefs.village(this) : village,
                        photo == null ? Prefs.photo(this) : photo);
                if (name != null && !name.isEmpty()) Prefs.save(this, name, Prefs.email(this), me);
                loadProfilePrefs();
            } else {
                Map<String, Object> m = new HashMap<>();
                m.put("name", Prefs.name(this));
                m.put("email", Prefs.email(this));
                m.put("phone", me);
                m.put("village", Prefs.village(this));
                m.put("uid", fu.getUid());
                db.collection("users").document(me).set(m, SetOptions.merge());
            }
        });
    }

    private void showEditProfileDialog() {
        dlgPhotoB64 = null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), 0);

        dlgPhoto = new ImageView(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(88), dp(88));
        plp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        dlgPhoto.setLayoutParams(plp);
        dlgPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap cur = ImageUtil.fromBase64(Prefs.photo(this));
        if (cur != null) {
            dlgPhoto.setImageBitmap(cur);
        } else {
            dlgPhoto.setImageResource(R.drawable.ic_person);
            dlgPhoto.setPadding(dp(20), dp(20), dp(20), dp(20));
        }
        dlgPhoto.setOnClickListener(v -> photoPicker.launch("image/*"));
        box.addView(dlgPhoto);

        TextView hint = new TextView(this);
        hint.setText("फोटो बदलने के लिए फोटो पर दबाओ");
        hint.setTextSize(11);
        hint.setGravity(android.view.Gravity.CENTER);
        box.addView(hint);

        EditText etName = new EditText(this);
        etName.setHint("नाम");
        etName.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        etName.setText(Prefs.name(this));
        box.addView(etName);

        EditText etVillage = new EditText(this);
        etVillage.setHint("गाँव का नाम");
        etVillage.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        etVillage.setText(Prefs.village(this));
        box.addView(etVillage);

        TextView info = new TextView(this);
        info.setText("मोबाइल: +91 " + me + "\nEmail: " + Prefs.email(this)
                + "\n(नंबर बदलना हो तो \"प्रोफाइल बदलो\" से नया प्रोफाइल जोड़ो)");
        info.setTextSize(12);
        info.setPadding(0, dp(10), 0, 0);
        box.addView(info);

        new AlertDialog.Builder(this)
                .setTitle("प्रोफाइल एडिट करो")
                .setView(box)
                .setPositiveButton("सेव", (d, w) -> {
                    String n = etName.getText().toString().trim();
                    String v = etVillage.getText().toString().trim();
                    if (n.isEmpty()) return;
                    String photo = dlgPhotoB64 != null ? dlgPhotoB64 : Prefs.photo(this);
                    Prefs.save(this, n, Prefs.email(this), me);
                    Prefs.saveExtra(this, v, photo);
                    loadProfilePrefs();
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", n);
                    m.put("village", v);
                    if (!photo.isEmpty()) m.put("photo", photo);
                    FirebaseUser fu = FirebaseAuth.getInstance().getCurrentUser();
                    if (fu != null) m.put("uid", fu.getUid());
                    db.collection("users").document(me).set(m, SetOptions.merge())
                            .addOnFailureListener(e -> Toast.makeText(this,
                                    "सर्वर पर सेव नहीं हुआ: " + e.getMessage(), Toast.LENGTH_LONG).show());
                })
                .setNegativeButton("रद्द", null)
                .setNeutralButton("प्रोफाइल बदलो", (d, w) -> {
                    Intent i = new Intent(this, LoginActivity.class);
                    i.putExtra(LoginActivity.EXTRA_PICKER, true);
                    startActivity(i);
                    finish();
                })
                .show();
    }

    // ---------------------------------------------------------------- mode / role

    private void selectMode(String m) {
        if (m.equals(mode) && !m.isEmpty()) m = M_NONE;   // tap again = close
        mode = m;
        role = R_NONE;
        actionKind = A_NONE;
        nearby.stopAll();
        nearbyConnected = false;
        pendingWifi = null;

        b.switchWifi.setChecked(M_WIFI.equals(mode));
        b.switchBluetooth.setChecked(M_BT.equals(mode));
        b.llDevices.removeAllViews();
        b.imgQr.setVisibility(View.GONE);
        b.btnNearbyAction.setVisibility(View.GONE);
        b.tvNearbyInfo.setText("");

        if (M_NONE.equals(mode)) {
            b.cardNearby.setVisibility(View.GONE);
        } else {
            b.cardNearby.setVisibility(View.VISIBLE);
            b.tvNearbyTitle.setText(M_WIFI.equals(mode) ? "Wi-Fi" : "Bluetooth");
            b.tvNearbyInfo.setText("क्या करना है? Send या Receive चुनो");
        }
        styleRoleButtons();
    }

    private void styleRoleButtons() {
        b.btnRoleSend.setBackgroundResource(role == R_SEND ? R.drawable.bg_send_button : R.drawable.bg_row_violet);
        b.btnRoleReceive.setBackgroundResource(role == R_RECEIVE ? R.drawable.bg_send_button : R.drawable.bg_row_teal);
    }

    private void selectRole(int r) {
        if (M_NONE.equals(mode)) return;
        role = r;
        actionKind = A_NONE;
        nearby.stopAll();
        nearbyConnected = false;
        pendingWifi = null;
        b.llDevices.removeAllViews();
        b.imgQr.setVisibility(View.GONE);
        b.btnNearbyAction.setVisibility(View.GONE);
        styleRoleButtons();

        if (M_WIFI.equals(mode)) {
            ensureWifiOn(this::afterWifiReady);
        } else {
            ensureNearbyPerms(() -> ensureBluetoothOn(this::afterBluetoothReady));
        }
    }

    // ---- Wi-Fi

    private boolean isWifiOn() {
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        return wm != null && wm.isWifiEnabled();
    }

    private void ensureWifiOn(Runnable then) {
        if (isWifiOn()) {
            then.run();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("वाई-फाई चालू करो")
                .setMessage("फाइल भेजने/पाने के लिए वाई-फाई ऑन करो, या हॉटस्पॉट ऑन करो। फिर वापस ऐप में आओ।")
                .setPositiveButton("वाई-फाई ऑन करो", (d, w) -> {
                    pendingWifi = then;
                    hotspotChosen = false;
                    startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                })
                .setNeutralButton("हॉटस्पॉट ऑन करो", (d, w) -> {
                    pendingWifi = then;
                    hotspotChosen = true;
                    openHotspotSettings();
                })
                .setNegativeButton("रद्द", null)
                .show();
    }

    private void openHotspotSettings() {
        try {
            Intent i = new Intent();
            i.setClassName("com.android.settings", "com.android.settings.TetherSettings");
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
            } catch (Exception e2) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        }
    }

    private void afterWifiReady() {
        ensureNearbyPerms(() -> {
            if (role == R_SEND) {
                actionKind = A_SCAN;
                b.tvNearbyAction.setText("QR स्कैन करो");
                b.btnNearbyAction.setVisibility(View.VISIBLE);
                b.tvNearbyInfo.setText("दूसरे फ़ोन में Wi-Fi → Receive खोलो, उसका QR स्कैन करो");
                launchScanner();
            } else {
                startReceiveWifi();
            }
        });
    }

    private void startReceiveWifi() {
        String token = randomToken(6);
        nearby.advertise("W:" + token, true);
        Bitmap qr = makeQr("fileshare://w/" + token);
        if (qr != null) {
            b.imgQr.setImageBitmap(qr);
            b.imgQr.setVisibility(View.VISIBLE);
        }
        b.tvNearbyInfo.setText("भेजने वाले से कहो: Wi-Fi → Send → यह QR स्कैन करे");
    }

    private void launchScanner() {
        ScanOptions o = new ScanOptions();
        o.setDesiredBarcodeFormats(ScanOptions.QR_CODE);
        o.setPrompt("रिसीव करने वाले फ़ोन का QR दिखाओ");
        o.setBeepEnabled(false);
        scanLauncher.launch(o);
    }

    private void handleQr(String content) {
        String pre = "fileshare://w/";
        if (!content.startsWith(pre)) {
            Toast.makeText(this, "यह FileShare का QR नहीं है", Toast.LENGTH_SHORT).show();
            return;
        }
        String token = content.substring(pre.length());
        nearby.discover("W:" + token, null, true);
    }

    // ---- Bluetooth

    private void ensureBluetoothOn(Runnable then) {
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null) {
            Toast.makeText(this, "इस फ़ोन में ब्लूटूथ नहीं है", Toast.LENGTH_LONG).show();
            return;
        }
        if (ad.isEnabled()) {
            then.run();
            return;
        }
        pendingBt = then;
        btEnable.launch(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
    }

    private void afterBluetoothReady() {
        if (role == R_SEND) {
            actionKind = A_DISCOVER;
            b.tvNearbyAction.setText("दोबारा खोजो");
            b.btnNearbyAction.setVisibility(View.VISIBLE);
            b.tvNearbyInfo.setText("आस-पास के डिवाइस खोज रहे हैं…");
            nearby.discover(null, "B:", false);
        } else {
            String dev = Prefs.name(this);
            if (dev.isEmpty()) dev = Build.MODEL;
            nearby.advertise("B:" + dev, false);
            b.tvNearbyInfo.setText("आपका नाम: " + dev + "\nभेजने वाले की लिस्ट में दिखेगा। रिक्वेस्ट आए तो कोड मिलाकर \"जोड़ो\" दबाओ");
        }
    }

    // ---- shared

    private void onNearbyActionClicked() {
        if (actionKind == A_SCAN) {
            launchScanner();
        } else if (actionKind == A_DISCOVER) {
            b.llDevices.removeAllViews();
            nearby.discover(null, "B:", false);
        } else if (actionKind == A_PICK) {
            filePicker.launch(new String[]{"*/*"});
        }
    }

    private void ensureNearbyPerms(Runnable then) {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            addIfMissing(need, "android.permission.BLUETOOTH_SCAN");
            addIfMissing(need, "android.permission.BLUETOOTH_ADVERTISE");
            addIfMissing(need, "android.permission.BLUETOOTH_CONNECT");
        }
        if (Build.VERSION.SDK_INT <= 32) addIfMissing(need, Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) addIfMissing(need, "android.permission.NEARBY_WIFI_DEVICES");
        if (need.isEmpty()) {
            then.run();
        } else {
            pendingAfterPerms = then;
            nearbyPerms.launch(need.toArray(new String[0]));
        }
    }

    private void addIfMissing(List<String> list, String perm) {
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) list.add(perm);
    }

    private final NearbyHelper.Listener nearbyListener = new NearbyHelper.Listener() {
        @Override public void onStatus(String msg) { b.tvNearbyInfo.setText(msg); }

        @Override public void onEndpointFound(String id, String displayName) {
            for (int i = 0; i < b.llDevices.getChildCount(); i++) {
                if (id.equals(b.llDevices.getChildAt(i).getTag())) return;
            }
            TextView row = new TextView(MainActivity.this);
            row.setTag(id);
            row.setText("📱  " + displayName);
            row.setTextColor(Color.WHITE);
            row.setTextSize(15);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackgroundResource(R.drawable.bg_row_violet);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> {
                b.tvNearbyInfo.setText(displayName + " को रिक्वेस्ट भेज दी — उसके मंज़ूर करने का इंतज़ार…");
                nearby.connect(id);
            });
            b.llDevices.addView(row);
            b.tvNearbyInfo.setText("डिवाइस चुनो:");
        }

        @Override public void onEndpointLost(String id) {
            for (int i = 0; i < b.llDevices.getChildCount(); i++) {
                if (id.equals(b.llDevices.getChildAt(i).getTag())) {
                    b.llDevices.removeViewAt(i);
                    return;
                }
            }
        }

        @Override public void onPairRequest(String id, String peerName, String digits) {
            String shown = peerName.length() > 2 && peerName.charAt(1) == ':' ? peerName.substring(2) : peerName;
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("ब्लूटूथ पेयरिंग रिक्वेस्ट")
                    .setMessage(shown + " जुड़ना चाहता है।\n\nपेयरिंग कोड: " + digits
                            + "\n(दोनों फ़ोन पर यही कोड दिखना चाहिए)")
                    .setCancelable(false)
                    .setPositiveButton("जोड़ो", (d, w) -> nearby.accept(id))
                    .setNegativeButton("रद्द", (d, w) -> nearby.reject(id))
                    .show();
        }

        @Override public void onConnected(String peerName) {
            nearbyConnected = true;
            String shown = peerName.length() > 2 && peerName.charAt(1) == ':' ? peerName.substring(2) : peerName;
            b.llDevices.removeAllViews();
            b.imgQr.setVisibility(View.GONE);
                if (role == R_SEND) {
                actionKind = A_PICK;
                b.tvNearbyAction.setText("फाइल चुनो");
                b.btnNearbyAction.setVisibility(View.VISIBLE);
                b.tvNearbyInfo.setText("जुड़ गए: " + shown + "\nअब फाइलें चुनो");
                filePicker.launch(new String[]{"*/*"});
            } else {
                b.tvNearbyInfo.setText("जुड़ गए: " + shown + "\nफाइल आने का इंतज़ार…");
            }
        }

        @Override public void onDisconnected() {
            nearbyConnected = false;
            actionKind = A_NONE;
            b.btnNearbyAction.setVisibility(View.GONE);
            b.tvNearbyInfo.setText("कनेक्शन टूट गया — Send/Receive दबाकर दोबारा जोड़ो");
            }

        @Override public void onSendDone(int count) {
            Toast.makeText(MainActivity.this, count + " फाइल भेज दीं ✓", Toast.LENGTH_LONG).show();
            b.tvNearbyInfo.setText("भेज दी गईं ✓ — और भेजनी हों तो \"फाइल चुनो\" दबाओ");
        }

        @Override public void onReceived(String fileName) {
            Toast.makeText(MainActivity.this, "मिली: " + fileName, Toast.LENGTH_LONG).show();
            b.tvNearbyInfo.setText("✓ मिली: " + fileName + "\nनीचे \"प्राप्त फाइलें\" में दिखेगी");
        }

        @Override public void onError(String msg) {
            Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
        }
    };

    private static String randomToken(int len) {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        Random r = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    private Bitmap makeQr(String text) {
        try {
            int size = 512;
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
            for (int x = 0; x < size; x++) {
                for (int y = 0; y < size; y++) bmp.setPixel(x, y, m.get(x, y) ? Color.BLACK : Color.WHITE);
            }
            return bmp;
        } catch (WriterException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- picking + sending (Wi-Fi / Bluetooth)

    private void onFilesPicked(List<Uri> uris) {
        final List<FileItem> items = new ArrayList<>();
        Set<String> have = new HashSet<>();
        ContentResolver cr = getContentResolver();
        long total = 0;
        for (Uri u : uris) {
            if (!have.add(u.toString())) continue;
            String name = "file";
            long size = 0;
            try (Cursor c = cr.query(u, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int si = c.getColumnIndex(OpenableColumns.SIZE);
                    if (ni >= 0) name = c.getString(ni);
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
                }
            } catch (Exception ignored) { }
            items.add(new FileItem(u, name, size, cr.getType(u)));
            total += size;
        }
        if (items.isEmpty()) return;

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size() && i < 5; i++) sb.append("• ").append(items.get(i).name).append('\n');
        if (items.size() > 5) sb.append("… और ").append(items.size() - 5).append(" फाइलें\n");
        sb.append("\nकुल: ").append(FileItem.formatSize(total));

        new AlertDialog.Builder(this)
                .setTitle(items.size() + " फाइलें भेजें?")
                .setMessage(sb.toString())
                .setPositiveButton("ओके", (d, w) -> {
                    if (!nearbyConnected) {
                        Toast.makeText(this, "कनेक्शन टूट गया है", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Toast.makeText(this, "भेज रहे हैं…", Toast.LENGTH_SHORT).show();
                    nearby.sendFiles(items);
                })
                .setNegativeButton("रद्द", null)
                .show();
    }

    // ---------------------------------------------------------------- received files list

    private void refreshReceived() {
        List<ReceivedStore.Entry> all = ReceivedStore.list(this);
        if (all.size() > 30) all = new ArrayList<>(all.subList(0, 30));
        receivedAdapter.setItems(all);
        b.tvReceivedEmpty.setText(all.isEmpty() ? "अभी कोई फाइल नहीं मिली" : "");
        b.tvReceivedEmpty.setVisibility(receivedExpanded && all.isEmpty() ? View.VISIBLE : View.GONE);
        b.rvReceived.setVisibility(receivedExpanded && !all.isEmpty() ? View.VISIBLE : View.GONE);
        b.tvReceivedArrow.setRotation(receivedExpanded ? 90f : 0f);
    }

    private void openInternetContacts() {
        b.cardContacts.setVisibility(View.VISIBLE);
        ensureContacts();
        b.cardContacts.post(() -> b.mainScroll.smoothScrollTo(0, b.cardContacts.getTop()));
    }

    private void toggleReceivedFiles() {
        receivedExpanded = !receivedExpanded;
        refreshReceived();
        if (receivedExpanded) {
            b.cardReceived.post(() -> b.mainScroll.smoothScrollTo(0, b.cardReceived.getBottom()));
        }
    }

    private void showTrackTab() {
        List<ReceivedStore.Entry> all = ReceivedStore.list(this);
        String message = "यहाँ फाइल ट्रांसफर की स्थिति दिखाई जाएगी।\n\n"
                + "प्राप्त फाइलें: " + all.size() + "\n"
                + "इंटरनेट से भेजी गई फाइलों की लाइव स्थिति के लिए अगला चरण में sent-transfer history जोड़ेंगे।";
        new AlertDialog.Builder(this)
                .setTitle("Track Tab / ट्रांसफर स्थिति")
                .setMessage(message)
                .setPositiveButton("ठीक है", null)
                .show();
    }

    private void openReceived(ReceivedStore.Entry e) {
        try {
            FileSaver.openFileWithChooser(this, Uri.parse(e.uri), e.name);
        } catch (Exception ex) {
            Toast.makeText(this, "फाइल नहीं खुल पाई (हट गई हो सकती है या खोलने वाला ऐप नहीं है)", Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- Internet: registered contacts -> chat

    private void openChat(Contact c) {
        Intent i = new Intent(this, ChatActivity.class);
        i.putExtra(ChatActivity.EXTRA_PHONE, c.key);
        i.putExtra(ChatActivity.EXTRA_NAME, c.name);
        startActivity(i);
    }

    private void ensureContacts() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            loadContacts();
        } else {
            contactsPermission.launch(Manifest.permission.READ_CONTACTS);
        }
    }

    private void loadContacts() {
        showContactsMessage(getString(R.string.contacts_loading));
        io.execute(() -> {
            List<Contact> list = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String[] proj = {
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
            };
            try (Cursor c = getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(0);
                        String num = c.getString(1);
                        if (num == null) continue;
                        String key = Prefs.last10(num);
                        if (key.length() != 10 || key.equals(me) || !seen.add(key)) continue;
                        list.add(new Contact(name == null || name.isEmpty() ? num : name, num.trim()));
                    }
                }
            } catch (Exception e) {
                main.post(() -> showContactsMessage(getString(R.string.contacts_none)));
                return;
            }
            main.post(() -> resolveRegistered(list));
        });
    }

    /** WhatsApp style: only contacts who have logged in to FileShare are shown. */
    private void resolveRegistered(List<Contact> device) {
        if (device.isEmpty()) {
            contactAdapter.setData(new ArrayList<>());
            updateContactsEmptyState();
            return;
        }
        final Map<String, Contact> byKey = new HashMap<>();
        for (Contact c : device) byKey.put(c.key, c);
        List<String> keys = new ArrayList<>(byKey.keySet());
        final List<Contact> found = new ArrayList<>();
        searchError = null;
        totalDevice = device.size();
        int chunks = (keys.size() + 9) / 10;
        final AtomicInteger left = new AtomicInteger(chunks);
        showContactsMessage("FileShare वाले कांटेक्ट खोज रहे हैं…");

        for (int i = 0; i < chunks; i++) {
            List<String> sub = new ArrayList<>(keys.subList(i * 10, Math.min(keys.size(), (i + 1) * 10)));
            db.collection("users").whereIn(FieldPath.documentId(), sub).get().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) {
                    for (DocumentSnapshot d : t.getResult().getDocuments()) {
                        Contact c = byKey.get(d.getId());
                        if (c != null) found.add(c);
                    }
                } else if (t.getException() != null) {
                    searchError = t.getException().getMessage();
                }
                if (left.decrementAndGet() == 0) {
                    Collections.sort(found, (x, y) -> x.name.toLowerCase(Locale.ROOT).compareTo(y.name.toLowerCase(Locale.ROOT)));
                    contactAdapter.setData(found);
                    if (found.isEmpty() && searchError != null) {
                        showContactsMessage("कांटेक्ट खोज फेल: " + searchError + "\n(दोबारा कोशिश के लिए दबाओ)");
                    } else if (found.isEmpty()) {
                        showContactsMessage("आपके " + totalDevice + " कांटेक्ट में से किसी ने इस ऐप में लॉगिन नहीं किया। "
                                + "दूसरे फ़ोन पर उसका नंबर इस फ़ोन में सेव होना चाहिए। (दोबारा खोजने के लिए दबाओ)");
                    } else {
                        updateContactsEmptyState();
                    }
                }
            });
        }
    }

    private void showContactsMessage(String msg) {
        b.tvContactsEmpty.setText(msg);
        b.tvContactsEmpty.setVisibility(View.VISIBLE);
    }

    private void updateContactsEmptyState() {
        if (contactAdapter.totalCount() == 0) {
            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
                showContactsMessage("आपके कांटेक्ट में अभी किसी ने FileShare में लॉगिन नहीं किया (दोबारा खोजने के लिए दबाओ)");
            return;
        }
        if (contactAdapter.matchCount() == 0) showContactsMessage(getString(R.string.contacts_none));
        else b.tvContactsEmpty.setVisibility(View.GONE);
    }

    private void applyExpanded(boolean expanded) {
        contactAdapter.setLimit(expanded ? Integer.MAX_VALUE : 3);
        ViewGroup.LayoutParams lp = b.rvContacts.getLayoutParams();
        lp.height = expanded ? dp(300) : ViewGroup.LayoutParams.WRAP_CONTENT;
        b.rvContacts.setLayoutParams(lp);
        b.rvContacts.setNestedScrollingEnabled(expanded);
        b.rvContacts.setOverScrollMode(expanded ? View.OVER_SCROLL_IF_CONTENT_SCROLLS : View.OVER_SCROLL_NEVER);
        TextView label = (TextView) ((ViewGroup) b.btnShowAllContacts).getChildAt(1);
        label.setText(contactsExpanded ? R.string.show_less : R.string.show_all_contacts);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
