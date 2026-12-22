package com.tarsem.fileshare;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.google.android.gms.nearby.Nearby;
import com.google.android.gms.nearby.connection.AdvertisingOptions;
import com.google.android.gms.nearby.connection.ConnectionInfo;
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback;
import com.google.android.gms.nearby.connection.ConnectionResolution;
import com.google.android.gms.nearby.connection.ConnectionsClient;
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo;
import com.google.android.gms.nearby.connection.DiscoveryOptions;
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback;
import com.google.android.gms.nearby.connection.Payload;
import com.google.android.gms.nearby.connection.PayloadCallback;
import com.google.android.gms.nearby.connection.PayloadTransferUpdate;
import com.google.android.gms.nearby.connection.Strategy;

import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Wi-Fi / Bluetooth device-to-device transfer (Google Nearby Connections). All callbacks run on the main thread. */
public class NearbyHelper {

    public interface Listener {
        void onStatus(String msg);
        void onEndpointFound(String id, String displayName);
        void onEndpointLost(String id);
        void onPairRequest(String id, String peerName, String digits);
        void onConnected(String peerName);
        void onDisconnected();
        void onSendDone(int count);
        void onReceived(String fileName);
        void onError(String msg);
    }

    private static final String SERVICE_ID = "com.tarsem.fileshare.NEARBY";

    private static class Meta {
        String name, mime;
        long size;
    }

    private final Context ctx;
    private final ConnectionsClient client;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool();

    private final Map<String, String> names = new HashMap<>();
    private final Map<Long, Meta> metas = new HashMap<>();
    private final Map<Long, Payload> streams = new HashMap<>();
    private final Set<Long> outgoing = new HashSet<>();
    private int sentCount;

    private String exactName;     // QR mode: connect to this advertiser automatically
    private String prefix;        // list mode: show advertisers with this prefix
    private boolean autoAccept;
    private boolean connected;
    private String peerId;

    public NearbyHelper(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.client = Nearby.getConnectionsClient(this.ctx);
        this.listener = listener;
    }

    public boolean isConnected() { return connected; }

    // ---------------------------------------------------------------- start / stop

    public void advertise(String endpointName, boolean autoAcceptConnections) {
        stopAll();
        autoAccept = autoAcceptConnections;
        client.startAdvertising(endpointName, SERVICE_ID, lifecycle,
                        new AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build())
                .addOnSuccessListener(v -> listener.onStatus("तैयार — सामने वाले फ़ोन का इंतज़ार"))
                .addOnFailureListener(e -> listener.onError("शुरू नहीं हो पाया: " + e.getMessage()));
    }

    /** exact != null: QR mode (auto connect). Otherwise lists endpoints whose name starts with prefix. */
    public void discover(String exact, String prefixFilter, boolean autoAcceptConnections) {
        stopAll();
        exactName = exact;
        prefix = prefixFilter;
        autoAccept = autoAcceptConnections;
        client.startDiscovery(SERVICE_ID, discovery,
                        new DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build())
                .addOnSuccessListener(v -> listener.onStatus("खोज रहे हैं…"))
                .addOnFailureListener(e -> listener.onError("खोज शुरू नहीं हुई: " + e.getMessage()));
    }

    public void connect(String endpointId) {
        String my = Prefs.name(ctx);
        if (my.isEmpty()) my = "FileShare";
        client.requestConnection(my, endpointId, lifecycle)
                .addOnFailureListener(e -> listener.onError("जुड़ नहीं पाए: " + e.getMessage()));
    }

    public void accept(String endpointId) { client.acceptConnection(endpointId, payloadCb); }

    public void reject(String endpointId) { client.rejectConnection(endpointId); }

    public void stopAll() {
        try { client.stopAdvertising(); } catch (Exception ignored) { }
        try { client.stopDiscovery(); } catch (Exception ignored) { }
        try { client.stopAllEndpoints(); } catch (Exception ignored) { }
        connected = false;
        peerId = null;
        exactName = null;
        prefix = null;
        names.clear();
        metas.clear();
        streams.clear();
        outgoing.clear();
        sentCount = 0;
    }

    // ---------------------------------------------------------------- sending

    public void sendFiles(List<FileItem> items) {
        if (!connected || peerId == null) {
            listener.onError("पहले दूसरे फ़ोन से कनेक्ट करो");
            return;
        }
        ContentResolver cr = ctx.getContentResolver();
        sentCount = 0;
        for (FileItem f : items) {
            try {
                InputStream in = cr.openInputStream(f.uri);
                if (in == null) continue;
                Payload p = Payload.fromStream(in);
                JSONObject j = new JSONObject();
                j.put("id", p.getId());
                j.put("name", f.name);
                j.put("size", f.size);
                j.put("mime", f.mime);
                client.sendPayload(peerId, Payload.fromBytes(j.toString().getBytes(StandardCharsets.UTF_8)));
                outgoing.add(p.getId());
                client.sendPayload(peerId, p);
            } catch (Exception e) {
                listener.onError("फाइल नहीं भेज पाए: " + f.name);
            }
        }
    }

    // ---------------------------------------------------------------- callbacks

    private final EndpointDiscoveryCallback discovery = new EndpointDiscoveryCallback() {
        @Override
        public void onEndpointFound(String id, DiscoveredEndpointInfo info) {
            String n = info.getEndpointName();
            if (exactName != null) {
                if (n.equals(exactName)) {
                    names.put(id, n);
                    listener.onStatus("डिवाइस मिल गया — जुड़ रहे हैं…");
                    connect(id);
                }
                return;
            }
            if (prefix != null && n.startsWith(prefix)) {
                names.put(id, n);
                listener.onEndpointFound(id, n.substring(prefix.length()));
            }
        }

        @Override
        public void onEndpointLost(String id) {
            listener.onEndpointLost(id);
        }
    };

    private final ConnectionLifecycleCallback lifecycle = new ConnectionLifecycleCallback() {
        @Override
        public void onConnectionInitiated(String id, ConnectionInfo info) {
            names.put(id, info.getEndpointName());
            if (autoAccept) {
                accept(id);
            } else {
                listener.onPairRequest(id, info.getEndpointName(), info.getAuthenticationDigits());
            }
        }

        @Override
        public void onConnectionResult(String id, ConnectionResolution result) {
            if (result.getStatus().isSuccess()) {
                connected = true;
                peerId = id;
                try { client.stopAdvertising(); } catch (Exception ignored) { }
                try { client.stopDiscovery(); } catch (Exception ignored) { }
                String n = names.get(id);
                listener.onConnected(n == null ? "device" : n);
            } else {
                connected = false;
                listener.onError("कनेक्शन नहीं बन पाया");
            }
        }

        @Override
        public void onDisconnected(String id) {
            connected = false;
            peerId = null;
            listener.onDisconnected();
        }
    };

    private final PayloadCallback payloadCb = new PayloadCallback() {
        @Override
        public void onPayloadReceived(String id, Payload p) {
            if (p.getType() == Payload.Type.BYTES) {
                byte[] b = p.asBytes();
                if (b == null) return;
                try {
                    JSONObject j = new JSONObject(new String(b, StandardCharsets.UTF_8));
                    Meta m = new Meta();
                    m.name = j.optString("name", "file");
                    m.mime = j.optString("mime", "");
                    m.size = j.optLong("size", 0);
                    long pid = j.getLong("id");
                    metas.put(pid, m);
                    tryStart(pid);
                } catch (Exception ignored) { }
            } else if (p.getType() == Payload.Type.STREAM) {
                streams.put(p.getId(), p);
                tryStart(p.getId());
            }
        }

        @Override
        public void onPayloadTransferUpdate(String id, PayloadTransferUpdate u) {
            long pid = u.getPayloadId();
            if (!outgoing.contains(pid)) return;
            int st = u.getStatus();
            if (st == PayloadTransferUpdate.Status.SUCCESS) {
                outgoing.remove(pid);
                sentCount++;
                if (outgoing.isEmpty()) listener.onSendDone(sentCount);
            } else if (st == PayloadTransferUpdate.Status.FAILURE || st == PayloadTransferUpdate.Status.CANCELED) {
                outgoing.remove(pid);
                listener.onError("एक फाइल नहीं जा पाई");
            }
        }
    };

    private void tryStart(long pid) {
        final Meta m = metas.get(pid);
        final Payload p = streams.get(pid);
        if (m == null || p == null) return;
        metas.remove(pid);
        streams.remove(pid);
        io.execute(() -> {
            FileSaver sv = null;
            boolean ok = false;
            long total = 0;
            android.net.Uri savedUri = null;
            try {
                Payload.Stream ps = p.asStream();
                if (ps == null) throw new Exception("no stream");
                try (InputStream in = ps.asInputStream()) {
                    sv = FileSaver.open(ctx, m.name, m.mime);
                    savedUri = sv.uri;
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        sv.out.write(buf, 0, n);
                        total += n;
                    }
                    ok = m.size <= 0 || total >= m.size;
                }
            } catch (Exception ignored) {
                ok = false;
            } finally {
                if (sv != null) sv.finish(ok);
            }
            if (ok) ReceivedStore.add(ctx, m.name, m.mime, total, savedUri);
            final boolean res = ok;
            main.post(() -> {
                if (res) listener.onReceived(m.name);
                else listener.onError("फाइल सेव नहीं हुई: " + m.name);
            });
        });
    }
}
