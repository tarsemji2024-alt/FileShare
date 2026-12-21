package com.tarsem.fileshare;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;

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

    private static final String M_INTERNET = "INTERNET";
    private static final String M_WIFI = "WIFI";
    private static final String M_BT = "BLUETOOTH";

    private ActivityMainBinding b;
    private boolean sendMode = true;
    private String mode = M_INTERNET;
    private boolean contactsExpanded = false;
    private boolean registeredLoaded = false;
    private boolean nearbyConnected = false;
    private boolean basicDone = false;

    private String me;
    private FirebaseFirestore db;
    private ContactAdapter contactAdapter;
    private FileAdapter fileAdapter;
    private NearbyHelper nearby;
    private Runnable pendingAfterPerms;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    // ---------------------------------------------------------------- permission / picker launchers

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

    private final ActivityResultLauncher<String[]> filePicker =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris == null || uris.isEmpty()) return;
                addFiles(uris);
            });

    private final ActivityResultLauncher<ScanOptions> scanLauncher =
            registerForActivityResult(new ScanContract(), result -> {
                String c = result.getContents();
                if (c == null) return;
                handleQr(c);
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

        fileAdapter = new FileAdapter();
        b.rvFiles.setLayoutManager(new LinearLayoutManager(this));
        b.rvFiles.setAdapter(fileAdapter);

        nearby = new NearbyHelper(this, nearbyListener);

        b.tabSend.setOnClickListener(v -> setTab(true));
        b.tabReceive.setOnClickListener(v -> setTab(false));
        b.profileCard.setOnClickListener(v -> showEditProfileDialog());
        loadProfilePrefs();
        syncProfile();
        bindTransferModeButtons();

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

        b.tvContactsEmpty.setOnClickListener(v -> {
            registeredLoaded = false;
            ensureContacts();
        });
        b.btnSelectFiles.setOnClickListener(v -> filePicker.launch(new String[]{"*/*"}));
        b.btnSend.setOnClickListener(v -> onSendClicked());
        b.btnNearbyAction.setOnClickListener(v -> onNearbyActionClicked());

        // phone = server: keep the transfer service running
        ContextCompat.startForegroundService(this, new Intent(this, TransferService.class));

        setTab(true);
        updateFileSummary();
        requestBasicPermissions();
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
        } else basicPerms.launch(need.toArray(new String[0]));
    }

    // ---------------------------------------------------------------- profile

    private void loadProfilePrefs() {
        String name = Prefs.name(this);
        b.tvName.setText(name.isEmpty() ? "FileShare User" : name);
        b.tvPhone.setText("+91 " + Prefs.phone(this));
        b.tvVillage.setText(Prefs.email(this));
    }

    /** Makes sure this user exists in the public directory (so contacts can see them). */
    private void syncProfile() {
        Map<String, Object> m = new HashMap<>();
        m.put("name", Prefs.name(this));
        m.put("email", Prefs.email(this));
        m.put("phone", me);
        com.google.firebase.auth.FirebaseUser fu = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
        if (fu != null) m.put("uid", fu.getUid());
        db.collection("users").document(me).set(m, SetOptions.merge());
    }

    private void showEditProfileDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), 0);

        EditText etName = new EditText(this);
        etName.setHint("नाम");
        etName.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        etName.setText(Prefs.name(this));
        box.addView(etName);

        EditText etEmail = new EditText(this);
        etEmail.setHint("Email ID");
        etEmail.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        etEmail.setText(Prefs.email(this));
        box.addView(etEmail);

        new AlertDialog.Builder(this)
                .setTitle("प्रोफाइल एडिट करो")
                .setView(box)
                .setPositiveButton("सेव", (d, w) -> {
                    String n = etName.getText().toString().trim();
                    String e = etEmail.getText().toString().trim();
                    if (n.isEmpty()) return;
                    Prefs.save(this, n, e, me);
                    loadProfilePrefs();
                    syncProfile();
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

    // ---------------------------------------------------------------- transfer mode (only ONE active)

    private void bindTransferModeButtons() {
        b.switchInternet.setOnClickListener(v -> selectMode(M_INTERNET));
        b.switchWifi.setOnClickListener(v -> selectMode(M_WIFI));
        b.switchBluetooth.setOnClickListener(v -> selectMode(M_BT));
        b.switchInternet.setChecked(true);
        b.switchWifi.setChecked(false);
        b.switchBluetooth.setChecked(false);
    }

    private void selectMode(String m) {
        mode = m;
        b.switchInternet.setChecked(M_INTERNET.equals(m));
        b.switchWifi.setChecked(M_WIFI.equals(m));
        b.switchBluetooth.setChecked(M_BT.equals(m));
        startFlow();
    }

    private void setTab(boolean send) {
        sendMode = send;
        int teal = getColor(R.color.teal);

        b.tabSend.setBackgroundResource(send ? R.drawable.bg_tab_send : R.drawable.bg_tab_receive);
        b.tabSend.setTextColor(send ? Color.WHITE : getColor(R.color.violet));
        b.tabReceive.setBackgroundResource(send ? R.drawable.bg_tab_receive : R.drawable.bg_tab_receive_selected);
        b.tabReceive.setTextColor(send ? teal : Color.WHITE);
        startFlow();
    }

    /** Called whenever the tab or the transfer mode changes. */
    private void startFlow() {
        if (nearby == null) return;
        nearby.stopAll();
        nearbyConnected = false;
        b.llDevices.removeAllViews();
        b.imgQr.setVisibility(View.GONE);
        b.tvNearbyInfo.setText("");

        boolean internet = M_INTERNET.equals(mode);
        b.cardContacts.setVisibility(internet ? View.VISIBLE : View.GONE);
        b.cardNearby.setVisibility(internet ? View.GONE : View.VISIBLE);
        b.cardFiles.setVisibility(View.GONE);
        b.btnSend.setVisibility(View.GONE);
        b.tvSendHint.setVisibility(View.GONE);

        String label = internet ? "इंटरनेट" : (M_WIFI.equals(mode) ? "वाई-फाई" : "ब्लूटूथ");
        b.tvStatusTitle.setText(label + (sendMode ? " • भेजना" : " • रिसीव"));

        if (internet) {
            b.tvStatusPill.setText(sendMode ? "कांटेक्ट चुनो" : "फाइल आने पर नोटिफिकेशन");
            if (!registeredLoaded && basicDone) ensureContacts();
            return;
        }

        b.tvStatusPill.setText("पेयरिंग");
        if (sendMode) {
            b.tvNearbyTitle.setText(M_WIFI.equals(mode) ? "Wi-Fi से भेजें" : "Bluetooth से भेजें");
            b.btnNearbyAction.setVisibility(View.VISIBLE);
            if (M_WIFI.equals(mode)) {
                b.tvNearbyAction.setText("QR स्कैन करो");
                b.tvNearbyInfo.setText("दूसरे फ़ोन में Receive → Wi-Fi खोलो, उस पर दिखा QR स्कैन करो");
            } else {
                b.tvNearbyAction.setText("डिवाइस खोजो");
                b.tvNearbyInfo.setText("दूसरे फ़ोन में Receive → Bluetooth खोलो, फिर यहाँ डिवाइस खोजो");
            }
        } else {
            b.tvNearbyTitle.setText(M_WIFI.equals(mode) ? "Wi-Fi से रिसीव करें" : "Bluetooth से रिसीव करें");
            b.btnNearbyAction.setVisibility(View.GONE);
            if (M_WIFI.equals(mode)) startReceiveWifi();
            else startReceiveBluetooth();
        }
    }

    // ---------------------------------------------------------------- Wi-Fi / Bluetooth (Nearby)

    private void startReceiveWifi() {
        ensureNearbyPerms(() -> {
            String token = randomToken(6);
            nearby.advertise("W:" + token, true);
            Bitmap qr = makeQr("fileshare://w/" + token);
            if (qr != null) {
                b.imgQr.setImageBitmap(qr);
                b.imgQr.setVisibility(View.VISIBLE);
            }
            b.tvNearbyInfo.setText("भेजने वाले से कहो: Send → Wi-Fi → यह QR स्कैन करे");
        });
    }

    private void startReceiveBluetooth() {
        ensureNearbyPerms(() -> {
            String dev = Prefs.name(this);
            if (dev.isEmpty()) dev = Build.MODEL;
            nearby.advertise("B:" + dev, false);
            b.tvNearbyInfo.setText("आपका नाम: " + dev + "\nभेजने वाले की लिस्ट में दिखेगा। पेयरिंग कोड दोनों फ़ोन पर मिलाकर Accept दबाओ");
        });
    }

    private void onNearbyActionClicked() {
        if (!sendMode) return;
        if (M_WIFI.equals(mode)) {
            ensureNearbyPerms(() -> {
                ScanOptions o = new ScanOptions();
                o.setDesiredBarcodeFormats(ScanOptions.QR_CODE);
                o.setPrompt("रिसीव करने वाले फ़ोन का QR दिखाओ");
                o.setBeepEnabled(false);
                scanLauncher.launch(o);
            });
        } else if (M_BT.equals(mode)) {
            ensureNearbyPerms(() -> {
                b.llDevices.removeAllViews();
                nearby.discover(null, "B:", false);
            });
        }
    }

    private void handleQr(String content) {
        String pre = "fileshare://w/";
        if (!content.startsWith(pre)) {
            Toast.makeText(this, "यह FileShare का QR नहीं है", Toast.LENGTH_SHORT).show();
            return;
        }
        String token = content.substring(pre.length());
        ensureNearbyPerms(() -> nearby.discover("W:" + token, null, true));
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
                b.tvNearbyInfo.setText(displayName + " से जुड़ रहे हैं…");
                nearby.connect(id);
            });
            b.llDevices.addView(row);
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
                    .setTitle("ब्लूटूथ पेयरिंग")
                    .setMessage(shown + " से जुड़ें?\n\nपेयरिंग कोड: " + digits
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
            b.tvStatusPill.setText("जुड़ गए ✓");
            if (sendMode) {
                b.tvNearbyInfo.setText("जुड़ गए: " + shown + "\nअब फाइल चुनो और SEND दबाओ");
                b.btnNearbyAction.setVisibility(View.GONE);
                b.cardFiles.setVisibility(View.VISIBLE);
                b.btnSend.setVisibility(View.VISIBLE);
                b.tvSendHint.setVisibility(View.VISIBLE);
                b.tvSendHint.setText("Sending to " + shown);
            } else {
                b.tvNearbyInfo.setText("जुड़ गए: " + shown + "\nफाइल आने का इंतज़ार…");
            }
        }

        @Override public void onDisconnected() {
            nearbyConnected = false;
            b.tvStatusPill.setText("डिस्कनेक्ट");
            b.tvNearbyInfo.setText("कनेक्शन टूट गया — दोबारा जोड़ो");
            if (sendMode) {
                b.btnNearbyAction.setVisibility(View.VISIBLE);
                b.cardFiles.setVisibility(View.GONE);
                b.btnSend.setVisibility(View.GONE);
                b.tvSendHint.setVisibility(View.GONE);
            }
        }

        @Override public void onSendDone(int count) {
            Toast.makeText(MainActivity.this, count + " फाइल भेज दीं ✓", Toast.LENGTH_LONG).show();
            b.tvNearbyInfo.setText("भेज दी गईं ✓ — और भेजनी हों तो फाइल चुनो");
            fileAdapter.setItems(new ArrayList<>());
            updateFileSummary();
        }

        @Override public void onReceived(String fileName) {
            Toast.makeText(MainActivity.this, "मिली: " + fileName + " (Downloads/FileShare)", Toast.LENGTH_LONG).show();
            b.tvNearbyInfo.setText("✓ मिली: " + fileName + "\nDownloads/FileShare में सेव हुई");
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
                }
                if (left.decrementAndGet() == 0) {
                    Collections.sort(found, (x, y) -> x.name.toLowerCase(Locale.ROOT).compareTo(y.name.toLowerCase(Locale.ROOT)));
                    registeredLoaded = true;
                    contactAdapter.setData(found);
                    updateContactsEmptyState();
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

    // ---------------------------------------------------------------- Files (Wi-Fi / Bluetooth send)

    private void addFiles(List<Uri> uris) {
        List<FileItem> items = new ArrayList<>(fileAdapter.getItems());
        Set<String> have = new HashSet<>();
        for (FileItem f : items) have.add(f.uri.toString());

        ContentResolver cr = getContentResolver();
        for (Uri u : uris) {
            if (!have.add(u.toString())) continue;
            try {
                cr.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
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
        }
        fileAdapter.setItems(items);
        updateFileSummary();
    }

    private void updateFileSummary() {
        long total = 0;
        List<FileItem> items = fileAdapter.getItems();
        for (FileItem f : items) total += f.size;
        b.tvSelectedSummary.setText("Selected (" + items.size() + " Files) • " + FileItem.formatSize(total));
    }

    private void onSendClicked() {
        if (!nearbyConnected) {
            Toast.makeText(this, "पहले दूसरे फ़ोन से जुड़ो", Toast.LENGTH_SHORT).show();
            return;
        }
        if (fileAdapter.getItems().isEmpty()) {
            Toast.makeText(this, "पहले फाइल सेलेक्ट करो", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "भेज रहे हैं…", Toast.LENGTH_SHORT).show();
        nearby.sendFiles(new ArrayList<>(fileAdapter.getItems()));
    }
}
