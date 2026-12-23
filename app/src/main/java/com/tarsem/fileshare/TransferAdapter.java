package com.tarsem.fileshare;

import android.content.Context;
import android.net.Uri;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.List;

public class TransferAdapter extends RecyclerView.Adapter<TransferAdapter.VH> {

    public interface Callbacks {
        void onDownload(Transfer t);
        void onReject(Transfer t);
        void onOpen(Transfer t, Uri savedUri);
    }

    private final List<Transfer> items = new ArrayList<>();
    private final String me;
    private final Callbacks cb;

    public TransferAdapter(String me, Callbacks cb) {
        this.me = me;
        this.cb = cb;
    }

    public void setItems(List<Transfer> data) {
        items.clear();
        items.addAll(data);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_transfer, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Transfer t = items.get(position);
        Context c = h.itemView.getContext();
        boolean mine = me.equals(t.from);

        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) h.bubble.getLayoutParams();
        lp.gravity = mine ? Gravity.END : Gravity.START;
        h.bubble.setLayoutParams(lp);
        h.bubble.setBackgroundResource(mine ? R.drawable.bg_row_purple : R.drawable.bg_glass_card);

        h.name.setText(t.name);
        String kind = ReceivedStore.kind(t.name, t.mime);
        String label;
        switch (kind) {
            case "image": label = "फोटो"; break;
            case "video": label = "वीडियो"; break;
            case "audio": label = "ऑडियो / MP3"; break;
            default: label = "डॉक्यूमेंट";
        }
        h.meta.setText(label + " • " + FileItem.formatSize(t.size));

        // where the real file is: downloaded copy (receiver) or original (sender)
        String savedStr = c.getSharedPreferences("downloads", Context.MODE_PRIVATE).getString(t.id, null);
        String outStr = c.getSharedPreferences("outbox", Context.MODE_PRIVATE).getString(t.id, null);
        String thumbStr = savedStr != null ? savedStr : outStr;

        Glide.with(c).clear(h.icon);
        if ("image".equals(kind) && thumbStr != null) {
            h.icon.setPadding(0, 0, 0, 0);
            h.icon.clearColorFilter();
            Glide.with(c).load(Uri.parse(thumbStr)).centerCrop().error(R.drawable.ic_image).into(h.icon);
        } else {
            int pad = (int) (12 * c.getResources().getDisplayMetrics().density);
            h.icon.setPadding(pad, pad, pad, pad);
            int res;
            int color;
            switch (kind) {
                case "image": res = R.drawable.ic_image; color = 0xFF81C784; break;
                case "video": res = R.drawable.ic_video; color = 0xFFFF8A65; break;
                case "audio": res = R.drawable.ic_music; color = 0xFF4DD0E1; break;
                default: res = R.drawable.ic_doc; color = 0xFF9FA8DA;
            }
            h.icon.setImageResource(res);
            h.icon.setColorFilter(color);
        }

        Integer pr = TransferService.progress.get(t.id);
        String pct = pr == null ? "" : " " + pr + "%";
        String err = TransferService.errors.get(t.id);
        String st = t.state;
        String status;
        boolean showButtons = false;
        String dlLabel = "डाउनलोड";

        if (mine) {
            switch (st) {
                case "offered": status = "भेजी गई • सामने वाले के डाउनलोड का इंतज़ार"; break;
                case "requested": status = "डाउनलोड की रिक्वेस्ट आई…"; break;
                case "connecting": status = "भेज रहे हैं…"; break;
                case "delivered": status = "✓ पहुँच गई"; break;
                case "rejected": status = "सामने वाले ने रिजेक्ट की"; break;
                case "failed": status = "ट्रांसफर फेल हुआ"; break;
                case "expired": status = "समय खत्म — रद्द"; break;
                default: status = st;
            }
        } else {
            switch (st) {
                case "offered": status = "आपको फाइल भेजी गई है"; showButtons = true; break;
                case "requested": status = "भेजने वाले के फ़ोन का इंतज़ार…" + pct; break;
                case "connecting": status = "डाउनलोड हो रही है…" + pct; break;
                case "delivered":
                    status = savedStr != null ? "✓ डाउनलोड हो गई — खोलने के लिए दबाओ" : "✓ डाउनलोड हो गई";
                    break;
                case "rejected": status = "आपने रिजेक्ट की"; break;
                case "failed": status = "फेल हुआ"; showButtons = true; dlLabel = "दोबारा कोशिश"; break;
                case "expired": status = "समय खत्म — रद्द"; break;
                default: status = st;
            }
            if (pr != null && ("offered".equals(st) || "failed".equals(st))) {
                status = "शुरू हो रही है…" + pct;
                showButtons = false;
            }
        }
        if (err != null && !err.isEmpty() && !"delivered".equals(st)) status = status + "\n⚠ " + err;
        h.status.setText(status);
        h.actions.setVisibility(showButtons ? View.VISIBLE : View.GONE);
        h.download.setText(dlLabel);
        h.download.setOnClickListener(v -> cb.onDownload(t));
        h.reject.setOnClickListener(v -> cb.onReject(t));

        final Uri savedUri = savedStr == null ? null : Uri.parse(savedStr);
        h.bubble.setOnClickListener(v -> {
            if (!mine && "delivered".equals(t.state) && savedUri != null) cb.onOpen(t, savedUri);
        });
    }

    @Override
    public int getItemCount() { return items.size(); }

    static class VH extends RecyclerView.ViewHolder {
        final LinearLayout bubble, actions;
        final ImageView icon;
        final TextView name, meta, status, download, reject;
        VH(View v) {
            super(v);
            bubble = v.findViewById(R.id.bubble);
            actions = v.findViewById(R.id.rowActions);
            icon = v.findViewById(R.id.imgTIcon);
            name = v.findViewById(R.id.tvTName);
            meta = v.findViewById(R.id.tvTMeta);
            status = v.findViewById(R.id.tvTStatus);
            download = v.findViewById(R.id.btnTDownload);
            reject = v.findViewById(R.id.btnTReject);
        }
    }
}
