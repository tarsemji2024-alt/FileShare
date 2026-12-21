package com.tarsem.fileshare;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

public class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {

    private final List<FileItem> items = new ArrayList<>();

    public void setItems(List<FileItem> data) {
        items.clear();
        items.addAll(data);
        notifyDataSetChanged();
    }

    public List<FileItem> getItems() { return items; }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        FileItem f = items.get(position);
        h.name.setText(f.name);
        h.size.setText("(" + FileItem.formatSize(f.size) + ")");
        int icon = R.drawable.ic_doc;
        if (f.mime.startsWith("audio")) icon = R.drawable.ic_music;
        else if (f.mime.startsWith("video")) icon = R.drawable.ic_video;
        else if (f.mime.startsWith("image")) icon = R.drawable.ic_image;
        h.icon.setImageResource(icon);
    }

    @Override
    public int getItemCount() { return items.size(); }

    static class VH extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, size;
        VH(View v) {
            super(v);
            icon = v.findViewById(R.id.imgFileType);
            name = v.findViewById(R.id.tvFileName);
            size = v.findViewById(R.id.tvFileSize);
        }
    }
}
