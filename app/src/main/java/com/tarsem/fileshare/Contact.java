package com.tarsem.fileshare;

public class Contact {
    public final String name;
    public final String phone;
    /** Last 10 digits of the number; this is also the Firestore user id. */
    public final String key;

    public Contact(String name, String phone) {
        this.name = name;
        this.phone = phone;
        this.key = Prefs.last10(phone);
    }
}
