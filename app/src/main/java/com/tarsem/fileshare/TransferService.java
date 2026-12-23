package com.tarsem.fileshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentChange;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.SessionDescription;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The phone is the "server":
 *  - sender side: waits for the receiver's download request, then streams the file over a WebRTC data channel
 *  - receiver side: when "download" is tapped, asks the sender's phone and saves into Downloads/FileShare
 * Firestore carries only small signalling data (offer/answer/ICE). The file itself never goes to the cloud.
 */
public class TransferService extends Service {

    public static final String ACTION_DOWNLOAD = "com.tarsem.fileshare.DOWNLOAD";
    public static final String EXTRA_ID = "id";

    private static final String CH_SERVICE = "fs_service";
    private static final String CH_INCOMING = "fs_incoming";
    private static final long OFFER_TTL_MS = 45L * 60L * 1000L;

    /** transferId -> percent, read by the chat screen. */
    static final ConcurrentHashMap<String, Integer> progress = new ConcurrentHashMap<>();
    /** transferId -> last error text, shown in the chat so a failure is never silent. */
    static final ConcurrentHashMap<String, String> errors = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static boolean rtcInit = false;

    static void addListener(Runnable r) { listeners.add(r); }
    static void removeListener(Runnable r) { listeners.remove(r); }
    static void changed() { for (Runnable r : listeners) r.run(); }

    private static class Session {
        final String id;
        final long att;
        final boolean sender;
        PeerConnection pc;
        DataChannel dc;
        ListenerRegistration iceReg, docReg;
        volatile boolean closed, done;
        boolean remoteSet, answerApplied;
        final List<IceCandidate> pending = new ArrayList<>();
        final AtomicBoolean sending = new AtomicBoolean(false);
        // sender
        String name;
        long size;
        // receiver
        String mime;
        FileSaver saver;
        long got;
        int lastPct = -1;

        Session(String id, long att, boolean sender) {
            this.id = id;
            this.att = att;
            this.sender = sender;
        }
    }

    private FirebaseFirestore db;
    private String me = "";
    private boolean started;
    private ListenerRegistration regIn, regOut;
    private PeerConnectionFactory factory;
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Long> serving = new ConcurrentHashMap<>();
    private final Handler mainH = new Handler(Looper.getMainLooper());

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        createChannels();
        Notification n = new NotificationCompat.Builder(this, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_send)
                .setContentTitle("FileShare चालू है")
                .setContentText("फाइल भेजने और पाने के लिए तैयार")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .build();
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);

        me = Prefs.phone(this);
        if (me.isEmpty() || FirebaseAuth.getInstance().getCurrentUser() == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!started) {
            started = true;
            init();
        }
        if (intent != null && ACTION_DOWNLOAD.equals(intent.getAction())) {
            String id = intent.getStringExtra(EXTRA_ID);
            if (id != null) startDownload(id);
        }
        return START_STICKY;
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel c1 = new NotificationChannel(CH_SERVICE, "FileShare service", NotificationManager.IMPORTANCE_MIN);
        NotificationChannel c2 = new NotificationChannel(CH_INCOMING, "Incoming files", NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(c1);
        nm.createNotificationChannel(c2);
    }

    private void init() {
        db = FirebaseFirestore.getInstance();
        synchronized (TransferService.class) {
            if (!rtcInit) {
                PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(getApplicationContext())
                                .createInitializationOptions());
                rtcInit = true;
            }
        }
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory();

        // Files offered to me -> notification
        regIn = db.collection("transfers").whereEqualTo("to", me).addSnapshotListener((snap, e) -> {
            if (snap == null) return;
            long last = Prefs.sp(this).getLong("last_notif", 0);
            long maxTs = last;
            for (DocumentChange ch : snap.getDocumentChanges()) {
                if (ch.getType() != DocumentChange.Type.ADDED) continue;
                DocumentSnapshot d = ch.getDocument();
                if (!"offered".equals(d.getString("state"))) continue;
                Long ts = d.getLong("ts");
                long t = ts == null ? 0 : ts;
                if (t <= last) continue;
                notifyIncoming(d);
                if (t > maxTs) maxTs = t;
            }
            if (maxTs > last) Prefs.sp(this).edit().putLong("last_notif", maxTs).apply();
        });

        // Files I offered -> serve download requests
        regOut = db.collection("transfers").whereEqualTo("from", me).addSnapshotListener((snap, e) -> {
            if (snap == null) return;
            for (DocumentSnapshot d : snap.getDocuments()) handleOutgoing(d);
        });
    }

    // ------------------------------------------------------------------ sender side

    private void handleOutgoing(DocumentSnapshot d) {
        String id = d.getId();
        String st = d.getString("state");
        if (st == null) return;
        switch (st) {
            case "requested": {
                Long att = d.getLong("att");
                String offer = d.getString("offerSdp");
                if (att == null || offer == null) return;
                Long cur = serving.get(id);
                if (cur != null && cur.longValue() == att.longValue()) return;
                serving.put(id, att);
                serve(d, att, offer);
                break;
            }
            case "delivered":
            case "rejected":
            case "expired":
                cleanOutgoing(id);
                break;
            case "offered": {
                Long ts = d.getLong("ts");
                if (ts != null && System.currentTimeMillis() - ts > OFFER_TTL_MS) {
                    db.collection("transfers").document(id).update("state", "expired");
                }
                break;
            }
            default:
                break;
        }
    }

    private void cleanOutgoing(String id) {
        getSharedPreferences("outbox", MODE_PRIVATE).edit().remove(id).apply();
        serving.remove(id);
        Session s = sessions.get(id);
        if (s != null && s.sender) close(s);
    }

    private void serve(DocumentSnapshot d, long att, String offer) {
        final String id = d.getId();
        String uriStr = getSharedPreferences("outbox", MODE_PRIVATE).getString(id, null);
        if (uriStr == null) {
            db.collection("transfers").document(id).update("state", "failed");
            return;
        }
        final Session s = new Session(id, att, true);
        s.name = d.getString("name");
        Long sz = d.getLong("size");
        s.size = sz == null ? 0 : sz;
        Session old = sessions.put(id, s);
        if (old != null) close(old);

        s.pc = factory.createPeerConnection(rtcConfig(), new PcObserver(s));
        if (s.pc == null) {
            close(s);
            return;
        }
        s.pc.setRemoteDescription(new SdpAdapter() {
            @Override public void onSetSuccess() {
                markRemoteSet(s);
                listenIce(s, "recv");
                s.pc.createAnswer(new SdpAdapter() {
                    @Override public void onCreateSuccess(SessionDescription desc) {
                        s.pc.setLocalDescription(new SdpAdapter() {
                            @Override public void onSetSuccess() {
                                Map<String, Object> up = new HashMap<>();
                                up.put("answerSdp", desc.description);
                                up.put("state", "connecting");
                                db.collection("transfers").document(id).update(up)
                                        .addOnFailureListener(e -> close(s));
                            }
                            @Override public void onSetFailure(String error) { close(s); }
                        }, desc);
                    }
                    @Override public void onCreateFailure(String error) { close(s); }
                }, new MediaConstraints());
            }
            @Override public void onSetFailure(String error) { close(s); }
        }, new SessionDescription(SessionDescription.Type.OFFER, offer));
    }

    private void startSending(final Session s) {
        if (!s.sending.compareAndSet(false, true)) return;
        io.execute(() -> {
            String uriStr = getSharedPreferences("outbox", MODE_PRIVATE).getString(s.id, null);
            DataChannel dc = s.dc;
            if (uriStr == null || dc == null) {
                close(s);
                return;
            }
            ContentResolver cr = getContentResolver();
            try (InputStream in = cr.openInputStream(Uri.parse(uriStr))) {
                if (in == null) throw new IOException("cannot open file");
                JSONObject h = new JSONObject();
                h.put("name", s.name == null ? "file" : s.name);
                h.put("size", s.size);
                dc.send(new DataChannel.Buffer(ByteBuffer.wrap(h.toString().getBytes(StandardCharsets.UTF_8)), false));

                byte[] buf = new byte[16 * 1024];
                int n;
                while (!s.closed && (n = in.read(buf)) > 0) {
                    while (!s.closed && dc.bufferedAmount() > 1_000_000L) Thread.sleep(15);
                    if (s.closed) break;
                    dc.send(new DataChannel.Buffer(ByteBuffer.wrap(Arrays.copyOf(buf, n)), true));
                }
                if (!s.closed) {
                    dc.send(new DataChannel.Buffer(ByteBuffer.wrap("EOF".getBytes(StandardCharsets.UTF_8)), false));
                    int guard = 0;
                    while (!s.closed && dc.bufferedAmount() > 0 && guard < 2000) {
                        Thread.sleep(15);
                        guard++;
                    }
                }
            } catch (Exception ex) {
                close(s);
            }
        });
    }

    // ------------------------------------------------------------------ receiver side

    private void setError(String id, String msg) {
        errors.put(id, msg);
        progress.remove(id);
        changed();
    }

    private void startDownload(final String id) {
        Session existing = sessions.get(id);
        if (existing != null && !existing.sender && !existing.closed && !existing.done) return;
        errors.remove(id);
        progress.put(id, 0);
        changed();
        db.collection("transfers").document(id).get().addOnSuccessListener(d -> {
            if (!d.exists()) { setError(id, "ट्रांसफर रिकॉर्ड नहीं मिला"); return; }
            String st = d.getString("state");
            if (!"offered".equals(st) && !"failed".equals(st) && !"requested".equals(st)) {
                progress.remove(id);
                changed();
                return;
            }
            io.execute(() -> {
                try {
                    beginReceive(d);
                } catch (Throwable t) {
                    setError(id, "शुरू नहीं हो पाया: " + t);
                }
            });
        }).addOnFailureListener(e -> setError(id, "सर्वर से पढ़ नहीं पाए (Firestore rules?): " + e.getMessage()));
    }

    private void beginReceive(DocumentSnapshot d) {
        final String id = d.getId();
        final long att = System.currentTimeMillis();
        final Session s = new Session(id, att, false);
        s.name = d.getString("name");
        s.mime = d.getString("mime");
        Long sz = d.getLong("size");
        s.size = sz == null ? 0 : sz;
        Session old = sessions.put(id, s);
        if (old != null) close(old);
        progress.put(id, 0);
        changed();

        s.pc = factory.createPeerConnection(rtcConfig(), new PcObserver(s));
        if (s.pc == null) {
            setError(id, "WebRTC शुरू नहीं हुआ");
            close(s);
            return;
        }
        s.dc = s.pc.createDataChannel("file", new DataChannel.Init());
        s.dc.registerObserver(new DcObserver(s));

        s.pc.createOffer(new SdpAdapter() {
            @Override public void onCreateSuccess(SessionDescription desc) {
                s.pc.setLocalDescription(new SdpAdapter() {
                    @Override public void onSetSuccess() {
                        Map<String, Object> up = new HashMap<>();
                        up.put("offerSdp", desc.description);
                        up.put("att", att);
                        up.put("answerSdp", FieldValue.delete());
                        up.put("state", "requested");
                        db.collection("transfers").document(id).update(up)
                                .addOnFailureListener(e -> {
                                    setError(id, "रिक्वेस्ट सर्वर ने नहीं मानी (Firestore rules?): " + e.getMessage());
                                    close(s);
                                });
                        listenAnswer(s);
                    }
                    @Override public void onSetFailure(String error) { failReceive(s); }
                }, desc);
            }
            @Override public void onCreateFailure(String error) { failReceive(s); }
        }, new MediaConstraints());
    }

    private void listenAnswer(final Session s) {
        s.docReg = db.collection("transfers").document(s.id).addSnapshotListener((snap, e) -> {
            if (snap == null || !snap.exists() || s.closed) return;
            String ans = snap.getString("answerSdp");
            Long att = snap.getLong("att");
            if (ans == null || att == null || att.longValue() != s.att) return;
            synchronized (s) {
                if (s.answerApplied) return;
                s.answerApplied = true;
            }
            s.pc.setRemoteDescription(new SdpAdapter() {
                @Override public void onSetSuccess() {
                    markRemoteSet(s);
                    listenIce(s, "send");
                }
                @Override public void onSetFailure(String error) { failReceive(s); }
            }, new SessionDescription(SessionDescription.Type.ANSWER, ans));
        });
    }

    private void onReceiveMessage(Session s, DataChannel.Buffer buffer) {
        ByteBuffer data = buffer.data;
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);

        if (!buffer.binary) {
            String txt = new String(bytes, StandardCharsets.UTF_8);
            if ("EOF".equals(txt)) {
                finishReceive(s);
                return;
            }
            try {
                JSONObject j = new JSONObject(txt);
                s.name = j.optString("name", s.name);
                s.size = j.optLong("size", s.size);
                s.saver = FileSaver.open(this, s.name, s.mime);
            } catch (Exception ex) {
                failReceive(s);
            }
            return;
        }
        if (s.saver == null) return;
        try {
            s.saver.out.write(bytes);
            s.got += bytes.length;
            if (s.size > 0) {
                int pct = (int) Math.min(100L, (s.got * 100L) / s.size);
                if (pct != s.lastPct) {
                    s.lastPct = pct;
                    progress.put(s.id, pct);
                    changed();
                }
            }
        } catch (IOException ex) {
            failReceive(s);
        }
    }

    private void finishReceive(final Session s) {
        if (s.done || s.closed) return;
        boolean complete = s.saver != null && (s.size <= 0 || s.got >= s.size);
        if (!complete) {
            failReceive(s);
            return;
        }
        s.done = true;
        android.net.Uri savedUri = s.saver.uri;
        s.saver.finish(true);
        s.saver = null;
        ReceivedStore.add(this, s.name, s.mime, s.got, savedUri);
        if (savedUri != null) {
            getSharedPreferences("downloads", MODE_PRIVATE).edit().putString(s.id, savedUri.toString()).apply();
        }
        errors.remove(s.id);
        progress.remove(s.id);
        changed();
        db.collection("transfers").document(s.id).update("state", "delivered");
        deleteIce(s.id);
        mainH.postDelayed(() -> close(s), 3000);
    }

    private void failReceive(Session s) {
        failReceive(s, "कनेक्शन नहीं बन पाया (दोनों फ़ोन पर इंटरनेट और भेजने वाले की ऐप चालू होनी चाहिए)");
    }

    private void failReceive(Session s, String why) {
        if (s.done || s.closed) return;
        db.collection("transfers").document(s.id).update("state", "failed");
        setError(s.id, why);
        close(s);
    }

    // ------------------------------------------------------------------ WebRTC helpers

    private PeerConnection.RTCConfiguration rtcConfig() {
        List<PeerConnection.IceServer> ice = new ArrayList<>();
        ice.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());
        ice.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer());
        PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(ice);
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        return cfg;
    }

    private void markRemoteSet(Session s) {
        synchronized (s) {
            s.remoteSet = true;
            for (IceCandidate c : s.pending) s.pc.addIceCandidate(c);
            s.pending.clear();
        }
    }

    private void addRemoteIce(Session s, IceCandidate c) {
        synchronized (s) {
            if (s.closed || s.pc == null) return;
            if (s.remoteSet) s.pc.addIceCandidate(c);
            else s.pending.add(c);
        }
    }

    private void listenIce(final Session s, String role) {
        s.iceReg = db.collection("transfers").document(s.id).collection("ice")
                .whereEqualTo("role", role)
                .addSnapshotListener((snap, e) -> {
                    if (snap == null || s.closed) return;
                    for (DocumentChange ch : snap.getDocumentChanges()) {
                        if (ch.getType() != DocumentChange.Type.ADDED) continue;
                        DocumentSnapshot d = ch.getDocument();
                        Long a = d.getLong("att");
                        Long idx = d.getLong("idx");
                        String sdp = d.getString("sdp");
                        if (a == null || a.longValue() != s.att || idx == null || sdp == null) continue;
                        addRemoteIce(s, new IceCandidate(d.getString("mid"), idx.intValue(), sdp));
                    }
                });
    }

    private void deleteIce(String id) {
        db.collection("transfers").document(id).collection("ice").get().addOnSuccessListener(qs -> {
            for (DocumentSnapshot d : qs.getDocuments()) d.getReference().delete();
        });
    }

    private void close(final Session s) {
        if (s.closed) return;
        s.closed = true;
        sessions.remove(s.id, s);
        if (s.iceReg != null) s.iceReg.remove();
        if (s.docReg != null) s.docReg.remove();
        if (s.saver != null && !s.done) {
            s.saver.finish(false);
            s.saver = null;
        }
        io.execute(() -> {
            try {
                if (s.dc != null) {
                    s.dc.close();
                    s.dc.dispose();
                }
            } catch (Exception ignored) { }
            try {
                if (s.pc != null) {
                    s.pc.close();
                    s.pc.dispose();
                }
            } catch (Exception ignored) { }
        });
    }

    private class PcObserver implements PeerConnection.Observer {
        private final Session s;
        PcObserver(Session s) { this.s = s; }

        @Override public void onIceCandidate(IceCandidate c) {
            Map<String, Object> m = new HashMap<>();
            m.put("role", s.sender ? "send" : "recv");
            m.put("att", s.att);
            m.put("mid", c.sdpMid);
            m.put("idx", c.sdpMLineIndex);
            m.put("sdp", c.sdp);
            db.collection("transfers").document(s.id).collection("ice").add(m);
        }

        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState st) {
            if (st == PeerConnection.IceConnectionState.FAILED && !s.done) {
                if (s.sender) close(s);
                else failReceive(s);
            }
        }

        @Override public void onDataChannel(DataChannel ch) {
            if (!s.sender) return;
            s.dc = ch;
            ch.registerObserver(new DcObserver(s));
            if (ch.state() == DataChannel.State.OPEN) startSending(s);
        }

        @Override public void onSignalingChange(PeerConnection.SignalingState st) { }
        @Override public void onIceConnectionReceivingChange(boolean receiving) { }
        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState st) { }
        @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) { }
        @Override public void onAddStream(MediaStream stream) { }
        @Override public void onRemoveStream(MediaStream stream) { }
        @Override public void onRenegotiationNeeded() { }
    }

    private class DcObserver implements DataChannel.Observer {
        private final Session s;
        DcObserver(Session s) { this.s = s; }

        @Override public void onBufferedAmountChange(long previousAmount) { }

        @Override public void onStateChange() {
            if (s.sender && s.dc != null && s.dc.state() == DataChannel.State.OPEN) startSending(s);
        }

        @Override public void onMessage(DataChannel.Buffer buffer) {
            if (!s.sender) onReceiveMessage(s, buffer);
        }
    }

    // ------------------------------------------------------------------ notifications

    private void notifyIncoming(DocumentSnapshot d) {
        String from = d.getString("from");
        String name = d.getString("name");
        Long size = d.getLong("size");
        if (from == null) return;
        Intent i = new Intent(this, ChatActivity.class);
        i.putExtra(ChatActivity.EXTRA_PHONE, from);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, d.getId().hashCode(), i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new NotificationCompat.Builder(this, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_send)
                .setContentTitle("आपको एक फाइल भेजी गई है")
                .setContentText((name == null ? "file" : name) + " • " + FileItem.formatSize(size == null ? 0 : size)
                        + " • " + from)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(d.getId().hashCode(), n);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (regIn != null) regIn.remove();
        if (regOut != null) regOut.remove();
        for (Session s : new ArrayList<>(sessions.values())) close(s);
        io.shutdown();
        started = false;
    }
}
