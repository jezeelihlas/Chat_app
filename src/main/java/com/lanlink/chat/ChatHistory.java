package com.lanlink.chat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded, client-local history. It is never sent back to the server. */
public final class ChatHistory {
    public static final int DEFAULT_LIMIT = 500;
    private final int limit;
    private final Map<String, ChatMessage> byId = new LinkedHashMap<>();

    public ChatHistory() { this(DEFAULT_LIMIT); }
    public ChatHistory(int limit) {
        if (limit < 1) throw new IllegalArgumentException("limit must be positive");
        this.limit = limit;
    }

    /** @return false if a message with this ID was already stored. */
    public synchronized boolean add(ChatMessage message) {
        if (byId.containsKey(message.messageId())) return false;
        byId.put(message.messageId(), message);
        while (byId.size() > limit) byId.remove(byId.keySet().iterator().next());
        return true;
    }

    public synchronized List<ChatMessage> snapshot() {
        return byId.values().stream().sorted(Comparator.comparingLong(ChatMessage::timestamp).thenComparing(ChatMessage::messageId)).toList();
    }

    /** All Users shows broadcasts; selective rooms are the sender plus the exact recipient set. */
    public synchronized List<ChatMessage> forSelection(String selfId, Set<String> selectedIds, boolean everyone) {
        Set<String> audience = new java.util.HashSet<>(selectedIds);
        audience.add(selfId);
        return snapshot().stream().filter(message -> everyone
                ? message.broadcast()
                : !message.broadcast() && message.audienceIds().equals(audience)).toList();
    }

    public synchronized int size() { return byId.size(); }
    public synchronized void clear() { byId.clear(); }
}
