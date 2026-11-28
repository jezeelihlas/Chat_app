package com.lanlink.tcp;

import com.lanlink.protocol.Protocol;
import com.lanlink.server.ChatServer;
import com.lanlink.support.TestChatClient;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** M1: DELIVERED after the server writes every recipient copy; READ forwarded once, only from real recipients. */
class ReceiptIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(4);

    @ParameterizedTest
    @ValueSource(strings = {"nio", "classic"})
    void deliveredThenReadReachTheSender(String mode) throws Exception {
        int port = TestChatClient.freeTcpUdpPair();
        Thread server = new Thread(() -> { try { ChatServer.start(mode, "127.0.0.1", port); } catch (Exception ex) { ex.printStackTrace(); } }, "receipt-test-" + mode);
        server.setDaemon(true);
        server.start();
        try (TestChatClient alice = TestChatClient.connectWhenReady(port);
             TestChatClient bob = new TestChatClient(port);
             TestChatClient carol = new TestChatClient(port)) {
            String aliceId = alice.join("alice", TestTokens.issue("alice"));
            String bobId = bob.join("bob", TestTokens.issue("bob"));
            carol.join("carol", TestTokens.issue("carol"));

            alice.send("CHAT\t" + Protocol.enc("hi bob") + "\t" + bobId);
            String messageId = alice.await("CHAT", WAIT)[1];
            String[] delivered = alice.await("DELIVERED", WAIT);
            assertEquals(messageId, delivered[1]);
            assertEquals("1", delivered[2], "one recipient copy written");
            assertEquals(messageId, bob.await("CHAT", WAIT)[1]);

            carol.send("READ\t" + messageId); // carol never received it: must be ignored
            alice.assertNo("READ", Duration.ofMillis(400));

            bob.send("READ\t" + messageId);
            String[] read = alice.await("READ", WAIT);
            assertEquals(messageId, read[1]);
            assertEquals(bobId, read[2]);
            bob.send("READ\t" + messageId); // duplicate receipt is not forwarded twice
            alice.assertNo("READ", Duration.ofMillis(300));

            alice.send("CHAT\t" + Protocol.enc("hello all") + "\t*");
            String broadcastId = alice.await("CHAT", WAIT)[1];
            String[] broadcastDelivered = alice.await("DELIVERED", WAIT);
            assertEquals(broadcastId, broadcastDelivered[1]);
            assertEquals("2", broadcastDelivered[2], "bob and carol");

            alice.send("TCP_PING\t7");
            assertEquals("7", alice.await("TCP_PONG", WAIT)[1]);
            assertEquals(aliceId.length(), 36, "server-issued UUID session id");
        } finally {
            ChatServer.stop(port);
            server.join(2000);
        }
    }
}
