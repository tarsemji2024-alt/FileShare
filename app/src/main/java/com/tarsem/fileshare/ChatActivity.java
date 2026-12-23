package com.tarsem.fileshare;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Chat-like screen: shows files sent to / received from one contact. */
public class ChatActivity extends AppCompatActivity {

    public static final String EXTRA_PHONE = "phone";
    public static final String EXTRA_NAME = "name";

    private String me;
    private String peer;
    private FirebaseFirestore db;
    private TransferAdapter adapter;
    private RecyclerView rv;
    private TextView empty;
    private ListenerRegistration reg;

    private final Runnable progressListener = () -> runOnUiThread(() -> adapter.notifyDataSetChanged());

    private final ActivityResultLauncher<String[]> filePicker =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris == null || uris.isEmpty()) return;
                sendFiles(uris);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chat);

        me = Prefs.phone(this);
        peer = Prefs.last10(getIntent().getStringExtra(EXTRA_PHONE));
        String name = getIntent().getStringExtra(EXTRA_NAME);
        if (name == null || name.isEmpty()) name = peer;
        db = FirebaseFirestore.getInstance();

        ((TextView) findViewById(R.id.tvPeerName)).setText(name);
        ((TextView) findViewById(R.id.tvPeerPhone)).setText("+91 " + peer);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        empty = findViewById(R.id.tvChatEmpty);

        adapter = new TransferAdapter(me, new TransferAdapter.Callbacks() {
            @Override public void onDownload(Transfer t) { download(t); }
            @Override public void onReject(Transfer t) {
                db.collection("transfers").document(t.id).update("state", "rejected")
                        .addOnSuccessListener(x -> Toast.makeText(ChatActivity.this, "रिजेक्ट कर दी", Toast.LENGTH_SHORT).show())
                        .addOnFailureListener(e -> Toast.makeText(ChatActivity.this,
                                "रिजेक्ट नहीं हो पाई (Firestore rules?): " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
            @Override public void onOpen(Transfer t, Uri savedUri) {
                try {
                    FileSaver.openFileWithChooser(ChatActivity.this, savedUri, t.name);
                } catch (Exception ex) {
                    Toast.makeText(ChatActivity.this, "फाइल नहीं खुल पाई", Toast.LENGTH_LONG).show();
                }
            }
        });
        rv = findViewById(R.id.rvChat);
        LinearLayoutManager lm = new LinearLayoutManager(this);
        lm.setStackFromEnd(true);
        rv.setLayoutManager(lm);
        rv.setAdapter(adapter);

        findViewById(R.id.btnPickFiles).setOnClickListener(v -> filePicker.launch(new String[]{"*/*"}));

        ContextCompat.startForegroundService(this, new Intent(this, TransferService.class));
        listen();
    }

    private void listen() {
        reg = db.collection("transfers").whereArrayContains("members", me).addSnapshotListener((snap, e) -> {
            if (snap == null) return;
            List<Transfer> list = new ArrayList<>();
            for (DocumentSnapshot d : snap.getDocuments()) {
                Transfer t = Transfer.of(d);
                if (t == null) continue;
                if (!(peer.equals(t.from) || peer.equals(t.to))) continue;
                list.add(t);
            }
            Collections.sort(list, (a, b) -> Long.compare(a.ts, b.ts));
            adapter.setItems(list);
            empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            if (!list.isEmpty()) rv.scrollToPosition(list.size() - 1);
        });
    }

    private void download(Transfer t) {
        Toast.makeText(this, "डाउनलोड शुरू हो रही है…", Toast.LENGTH_SHORT).show();
        TransferService.errors.remove(t.id);
        TransferService.progress.put(t.id, 0);
        adapter.notifyDataSetChanged();
        Intent i = new Intent(this, TransferService.class);
        i.setAction(TransferService.ACTION_DOWNLOAD);
        i.putExtra(TransferService.EXTRA_ID, t.id);
        ContextCompat.startForegroundService(this, i);
    }

    private void sendFiles(List<Uri> uris) {
        ContentResolver cr = getContentResolver();
        for (Uri u : uris) {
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
            if (name == null || name.trim().isEmpty() || "file".equals(name)) {
                String last = u.getLastPathSegment();
                if (last != null && !last.isEmpty()) name = last.substring(last.lastIndexOf('/') + 1);
            }
            String mime = cr.getType(u);

            String id = UUID.randomUUID().toString();
            // remember where the real file is (the original stays in storage)
            getSharedPreferences("outbox", MODE_PRIVATE).edit().putString(id, u.toString()).apply();

            Map<String, Object> m = new HashMap<>();
            m.put("from", me);
            m.put("to", peer);
            List<String> members = new ArrayList<>();
            members.add(me);
            members.add(peer);
            m.put("members", members);
            m.put("name", name);
            m.put("size", size);
            m.put("mime", mime == null ? "" : mime);
            m.put("state", "offered");
            m.put("ts", System.currentTimeMillis());
            db.collection("transfers").document(id).set(m)
                    .addOnFailureListener(e -> Toast.makeText(this, "भेज नहीं पाए: " + e.getMessage(), Toast.LENGTH_LONG).show());
        }
        Toast.makeText(this, "फाइल भेज दी — सामने वाला डाउनलोड करेगा तब आपका फ़ोन भेजेगा", Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        TransferService.addListener(progressListener);
    }

    @Override
    protected void onStop() {
        super.onStop();
        TransferService.removeListener(progressListener);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (reg != null) reg.remove();
    }
}
