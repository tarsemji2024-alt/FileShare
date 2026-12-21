package com.tarsem.fileshare;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ContactAdapter extends RecyclerView.Adapter<ContactAdapter.VH> {

    public interface OnContactClick { void onClick(Contact c); }

    private final List<Contact> all = new ArrayList<>();
    private final List<Contact> shown = new ArrayList<>();
    private final OnContactClick listener;
    private String query = "";
    private int limit = 3;   // collapsed: only first 3; Integer.MAX_VALUE when expanded

    public ContactAdapter(OnContactClick listener) {
        this.listener = listener;
    }

    public void setData(List<Contact> data) {
        all.clear();
        all.addAll(data);
        refresh();
    }

    public void setQuery(String q) {
        query = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        refresh();
    }

    public void setLimit(int limit) {
        this.limit = limit;
        refresh();
    }

    public int totalCount() { return all.size(); }

    public int matchCount() {
        int n = 0;
        for (Contact c : all) if (matches(c)) n++;
        return n;
    }

    private boolean matches(Contact c) {
        if (query.isEmpty()) return true;
        String digits = query.replaceAll("[^0-9]", "");
        return c.name.toLowerCase(Locale.ROOT).contains(query)
                || (!digits.isEmpty() && c.phone.replaceAll("[^0-9]", "").contains(digits));
    }

    private void refresh() {
        shown.clear();
        for (Contact c : all) {
            if (!matches(c)) continue;
            shown.add(c);
            if (shown.size() >= limit) break;
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_contact, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Contact c = shown.get(position);
        h.name.setText(c.name);
        h.phone.setText(c.phone);
        h.check.setVisibility(View.GONE);
        h.itemView.setOnClickListener(v -> listener.onClick(c));
    }

    @Override
    public int getItemCount() { return shown.size(); }

    static class VH extends RecyclerView.ViewHolder {
        final TextView name, phone;
        final CheckBox check;
        VH(View v) {
            super(v);
            name = v.findViewById(R.id.tvContactName);
            phone = v.findViewById(R.id.tvContactPhone);
            check = v.findViewById(R.id.cbContact);
        }
    }
}
