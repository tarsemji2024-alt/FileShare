package com.tarsem.fileshare;

import com.google.firebase.firestore.DocumentSnapshot;

/** One file offer between two users (stored in Firestore: transfers/{id}). */
public class Transfer {
    public String id, from, to, name, mime, state;
    public long size, ts;

    public static Transfer of(DocumentSnapshot d) {
        if (d == null || !d.exists()) return null;
        Transfer t = new Transfer();
        t.id = d.getId();
        t.from = d.getString("from");
        t.to = d.getString("to");
        t.name = d.getString("name");
        t.mime = d.getString("mime");
        t.state = d.getString("state");
        Long s = d.getLong("size");
        Long ts = d.getLong("ts");
        t.size = s == null ? 0 : s;
        t.ts = ts == null ? 0 : ts;
        if (t.from == null || t.to == null) return null;
        if (t.name == null) t.name = "file";
        if (t.state == null) t.state = "offered";
        return t;
    }
}
