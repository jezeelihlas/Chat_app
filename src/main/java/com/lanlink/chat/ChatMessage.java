package com.lanlink.chat;

import java.util.HashSet;
import java.util.Set;

/** One message delivered to this client during its current connection. */
public record ChatMessage(
        String messageId,
        String senderId,
        String senderName,
        Set<String> recipientIds,
        boolean broadcast,
        String text,
        long timestamp,
        Direction direction) {
    public enum Direction { SENT, RECEIVED }

    public ChatMessage {
        recipientIds = Set.copyOf(recipientIds);
    }

    /** Participants used to identify this exact selective conversation. */
    public Set<String> audienceIds() {
        Set<String> participants = new HashSet<>(recipientIds);
        participants.add(senderId);
        return Set.copyOf(participants);
    }
}
