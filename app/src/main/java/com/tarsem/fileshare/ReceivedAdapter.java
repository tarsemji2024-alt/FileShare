package com.tarsem.fileshare;

import android.content.Context;
import android.net.Uri;
import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

public class ReceivedAdapter extends RecyclerView.Adapter<ReceivedAdapter.VH> {

    public interface OnOpen { void open(ReceivedStore.Entry e); }

    private final List<ReceivedStore.Entry> items = new ArrayList<>();
    private final OnOpen cb;

    public ReceivedAdapter(OnOpen cb) { this.cb = cb; }

    public void setItems(List<ReceivedStore.Entry> data) {
        items.clear();
        items.addAll(data);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_received, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        ReceivedStore.Entry e = items.get(position);
        Context c = h.itemView.getContext();
        String kind = ReceivedStore.kind(e.name, e.mime);

        h.name.setText(e.name);
        String when = DateFormat.format("dd MMM, hh:mm a", new Date(e.ts)).toString();
        String label;
        switch (kind) {
            case "image": label = "फोटो"; break;
            case "video": label = "वीडियो"; break;
            case "audio": label = "ऑडियो"; break;
            default: label = "डॉक्यूमेंट";
        }
        h.meta.setText(label + " • " + FileItem.formatSize(e.size) + " • " + when);

        Glide.with(c).clear(h.thumb);
        if ("image".equals(kind)) {
            h.thumb.setPadding(0, 0, 0, 0);
            h.thumb.clearColorFilter();
            Glide.with(c).load(Uri.parse(e.uri)).centerCrop().error(R.drawable.ic_image).into(h.thumb);
        } else {
            int pad = (int) (12 * c.getResources().getDisplayMetrics().density);
            h.thumb.setPadding(pad, pad, pad, pad);
            int res;
            int color;
            switch (kind) {
                case "video": res = R.drawable.ic_video; color = 0xFFFF8A65; break;
                case "audio": res = R.drawable.ic_music; color = 0xFF4DD0E1; break;
                default: res = R.drawable.ic_doc; color = 0xFF9FA8DA;
            }
            h.thumb.setImageResource(res);
            h.thumb.setColorFilter(color);
        }
        h.itemView.setOnClickListener(v -> cb.open(e));
    }

    @Override
    public int getItemCount() { return items.size(); }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView thumb;
        final TextView name, meta;
        VH(View v) {
            super(v);
            thumb = v.findViewById(R.id.imgThumb);
            name = v.findViewById(R.id.tvRName);
            meta = v.findViewById(R.id.tvRMeta);
        }
    }
}
