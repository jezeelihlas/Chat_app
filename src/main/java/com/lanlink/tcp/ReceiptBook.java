package com.lanlink.tcp;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Client-side receipt state for messages this user sent.
 * ✓  = DELIVERED: the server finished writing the message to every recipient's TCP connection.
 * ✓✓ = READ: every recipient's client has shown the message on screen.
 *
 * READ and DELIVERED can arrive in either order (a fast reader can answer before a slow
 * recipient's copy is written), so the status is computed from both facts.
 */
public final class ReceiptBook {
    public enum Status { SENT, DELIVERED, READ }

    private static final class Entry {
        int recipients = -1; // unknown until DELIVERED arrives
        final Set<String> readers = new HashSet<>();
    }

    private final Map<String, Entry> entries = new HashMap<>();

    public synchronized void delivered(String messageId, int recipients) {
        entries.computeIfAbsent(messageId, id -> new Entry()).recipients = recipients;
    }

    public synchronized void read(String messageId, String readerId) {
        entries.computeIfAbsent(messageId, id -> new Entry()).readers.add(readerId);
    }

    public synchronized Status status(String messageId) {
        Entry entry = entries.get(messageId);
        if (entry == null) return Status.SENT;
        if (entry.recipients > 0 && entry.readers.size() >= entry.recipients) return Status.READ;
        if (entry.recipients >= 0 || !entry.readers.isEmpty()) return Status.DELIVERED;
        return Status.SENT;
    }

    /** Human-readable detail for a tooltip, e.g. "Delivered to 3 · read by 2 of 3". */
    public synchronized String describe(String messageId) {
        Entry entry = entries.get(messageId);
        if (entry == null) return "Sent to the server · waiting for delivery";
        String delivered = entry.recipients < 0 ? "Delivering" : "Delivered to " + entry.recipients;
        return delivered + " · read by " + entry.readers.size() + (entry.recipients < 0 ? "" : " of " + entry.recipients);
    }

    public synchronized void clear() {
        entries.clear();
    }

    /** Tick marks shown next to a sent message. */
    public static String mark(Status status) {
        return switch (status) {
            case SENT -> "•";          // • waiting
            case DELIVERED -> "✓";     // ✓
            case READ -> "✓✓";    // ✓✓
        };
    }
}
