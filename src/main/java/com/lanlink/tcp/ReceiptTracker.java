package com.lanlink.tcp;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Server-side memory of recently routed chat messages.
 * Used to check that a READ receipt comes from a real recipient and to find the sender
 * who must be told. Bounded, so it never grows without limit.
 */
public final class ReceiptTracker {
    private static final int MAX_TRACKED = 10_000;

    private record Tracked(String senderId, Set<String> recipients, Set<String> readers) { }

    private final Map<String, Tracked> recent = new LinkedHashMap<>(256, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Tracked> eldest) {
            return size() > MAX_TRACKED; // forget the oldest message once the limit is reached
        }
    };

    /** Remembers the sessions that were sent this message (for broadcasts: everyone who got a copy). */
    public synchronized void track(String messageId, String senderId, Collection<String> recipients) {
        recent.put(messageId, new Tracked(senderId, Set.copyOf(recipients), new HashSet<>()));
    }

    /**
     * Records that {@code readerId} displayed {@code messageId}.
     *
     * @return the sender's session id to notify, or empty when the message is unknown, the reader
     *         was not a recipient, or this reader already reported it (duplicates are ignored)
     */
    public synchronized Optional<String> markRead(String messageId, String readerId) {
        Tracked tracked = recent.get(messageId);
        if (tracked == null || !tracked.recipients().contains(readerId)) return Optional.empty();
        if (!tracked.readers().add(readerId)) return Optional.empty();
        return Optional.of(tracked.senderId());
    }
}
