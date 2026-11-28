package com.lanlink.nio;

import com.lanlink.protocol.Protocol;
import com.lanlink.security.Role;
import com.lanlink.security.TokenStore;
import com.lanlink.server.ChatServer;
import com.lanlink.support.TestChatClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/** M4 + M5: the NIO server only admits a JOIN carrying a valid token, even when the frame arrives in 1-byte pieces. */
class NioJoinTokenTest {
    private static final Duration WAIT = Duration.ofSeconds(4);
    private int port;
    private Thread server;

    @BeforeEach void startServer() throws Exception {
        port = TestChatClient.freeTcpUdpPair();
        server = new Thread(() -> { try { ChatServer.start("nio", "127.0.0.1", port); } catch (Exception ex) { ex.printStackTrace(); } }, "nio-join-test");
        server.setDaemon(true);
        server.start();
    }

    @AfterEach void stopServer() throws Exception {
        ChatServer.stop(port);
        server.join(2000);
    }

    @Test void validTokenSentOneByteAtATimeJoinsWithTheAccountName() throws Exception {
        String token = TokenStore.shared().issue("dilan", Role.USER, InetAddress.getLoopbackAddress()).token();
        try (TestChatClient client = TestChatClient.connectWhenReady(port)) {
            client.sendFragmented("JOIN\t" + Protocol.enc("someone-else") + "\t" + token, 1); // fragmented: the selector reassembles it
            String sessionId = client.await("IDENTITY", WAIT)[1];
            String[] users = client.await("USERS", WAIT);
            assertEquals(sessionId, users[1]);
            assertEquals("dilan", Protocol.dec(users[2]), "display name comes from the token, not from the requested name");
        }
    }

    @Test void joinWithoutATokenIsRejectedAndClosed() throws Exception {
        try (TestChatClient client = TestChatClient.connectWhenReady(port)) {
            client.send("JOIN\t" + Protocol.enc("intruder"));
            String reason = Protocol.dec(client.await("ERROR", WAIT)[1]);
            assertTrue(reason.startsWith("Login required"), reason);
            assertTrue(client.closedByServer(WAIT), "server closes the connection after the error");
        }
    }

    @Test void unknownExpiredAndForeignIpTokensAreRejected() throws Exception {
        TokenStore store = TokenStore.shared();
        String expired = store.issue("old", Role.USER, InetAddress.getLoopbackAddress(), Duration.ofMillis(-1)).token();
        String otherMachine = store.issue("thief", Role.USER, InetAddress.getByName("10.20.30.40")).token();
        for (String token : new String[]{"not-a-real-token", expired, otherMachine}) {
            try (TestChatClient client = TestChatClient.connectWhenReady(port)) {
                client.send("JOIN\t" + Protocol.enc("x") + "\t" + token);
                assertTrue(Protocol.dec(client.await("ERROR", WAIT)[1]).startsWith("Login required"));
                assertTrue(client.closedByServer(WAIT));
            }
        }
    }
}
