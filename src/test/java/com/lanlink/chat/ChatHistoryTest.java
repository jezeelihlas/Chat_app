package com.lanlink.chat;

import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class ChatHistoryTest {
    private ChatMessage message(String id, String sender, Set<String> recipients, boolean all, long time) {
        return new ChatMessage(id, sender, sender, recipients, all, "body " + id, time,
                sender.equals("me") ? ChatMessage.Direction.SENT : ChatMessage.Direction.RECEIVED);
    }

    @Test void historyIsBoundedDeduplicatedAndChronological() {
        ChatHistory history = new ChatHistory(3);
        assertTrue(history.add(message("m2", "me", Set.of("u"), false, 2)));
        assertTrue(history.add(message("m1", "me", Set.of("u"), false, 1)));
        assertFalse(history.add(message("m1", "me", Set.of("u"), false, 1)));
        assertTrue(history.add(message("m3", "me", Set.of("u"), false, 3)));
        assertTrue(history.add(message("m4", "me", Set.of("u"), false, 4)));
        assertEquals(3, history.size());
        assertEquals(java.util.List.of("m1", "m3", "m4"), history.snapshot().stream().map(ChatMessage::messageId).toList());
    }

    @Test void selectionFiltersExactOneToOneGroupAndBroadcastScopes() {
        ChatHistory history = new ChatHistory();
        history.add(message("direct", "me", Set.of("sara"), false, 1));
        history.add(message("group", "me", Set.of("sara", "nimal"), false, 2));
        history.add(message("broadcast", "me", Set.of(), true, 3));
        assertEquals(java.util.List.of("direct"), history.forSelection("me", Set.of("sara"), false).stream().map(ChatMessage::messageId).toList());
        assertEquals(java.util.List.of("group"), history.forSelection("me", Set.of("sara", "nimal"), false).stream().map(ChatMessage::messageId).toList());
        assertEquals(java.util.List.of("broadcast"), history.forSelection("me", Set.of(), true).stream().map(ChatMessage::messageId).toList());
    }

    @Test void aPrivateMessageIsOnlyInTheLocalRecipientsHistory() {
        ChatHistory sara = new ChatHistory();
        sara.add(message("private", "ahmed", Set.of("sara"), false, 1));
        assertEquals(1, sara.forSelection("sara", Set.of("ahmed"), false).size());
        ChatHistory nimal = new ChatHistory();
        assertTrue(nimal.forSelection("nimal", Set.of("ahmed"), false).isEmpty());
    }
    @Test void defaultSessionPolicyKeepsFiveHundredAndCanClearOnClose() {
        ChatHistory history = new ChatHistory();
        for (int i = 0; i < 505; i++) history.add(message("id-" + i, "me", Set.of("peer"), false, i));
        assertEquals(500, history.size());
        history.clear();
        assertEquals(0, history.size());
    }

    @Test void receivedDirectAndGroupMessagesUseTheSameStableAudienceKey() {
        ChatHistory history = new ChatHistory();
        history.add(new ChatMessage("direct-in", "sara", "Sara", Set.of("me"), false, "hello", 1, ChatMessage.Direction.RECEIVED));
        history.add(new ChatMessage("group-in", "sara", "Sara", Set.of("me", "nimal"), false, "group hello", 2, ChatMessage.Direction.RECEIVED));
        assertEquals(java.util.List.of("direct-in"), history.forSelection("me", Set.of("sara"), false).stream().map(ChatMessage::messageId).toList());
        assertEquals(java.util.List.of("group-in"), history.forSelection("me", Set.of("sara", "nimal"), false).stream().map(ChatMessage::messageId).toList());
    }

}
