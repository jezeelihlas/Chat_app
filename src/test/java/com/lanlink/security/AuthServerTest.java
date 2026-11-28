package com.lanlink.security;

import com.lanlink.support.TestCertificates;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** M5: register and login over real TLS, token issued and valid, replay and wrong password refused, admin role. */
class AuthServerTest {
    @Test void registerLoginReplayAndRolesOverTls() throws Exception {
        try (TestCertificates certs = new TestCertificates()) {
            Path users = Files.createTempFile(certs.directory, "users", ".db");
            Files.delete(users);
            TokenStore tokens = new TokenStore(Duration.ofHours(2));
            int port;
            try (ServerSocket probe = new ServerSocket(0)) { port = probe.getLocalPort(); }
            SSLContext serverContext = TlsContexts.server(certs.keyStore.toString(), TestCertificates.PASSWORD.toCharArray());
            AuthServer server = AuthServer.start("127.0.0.1", port, serverContext, new UserStore(users), tokens,
                    new ReplayGuard(Duration.ofSeconds(120)), Set.of("admin"));
            try {
                SSLContext trusted = TlsContexts.client(certs.trustStore.toString(), TestCertificates.PASSWORD.toCharArray());
                InetAddress loopback = InetAddress.getByName("127.0.0.1");
                AuthClient client = new AuthClient(trusted, "127.0.0.1", loopback, port);

                client.register("kasun", "kasun-pass");
                client.register("admin", "admin-pass");
                assertThrows(AuthClient.AuthException.class, () -> client.register("Kasun", "other-pass"));

                AuthClient.Login login = client.login("kasun", "kasun-pass");
                assertEquals(Role.USER, login.role());
                assertTrue(tokens.validate(login.token(), loopback).ok(), "token issued by the auth service is accepted for JOIN");
                assertEquals(Role.ADMIN, client.login("admin", "admin-pass").role());

                AuthClient.AuthException wrong = assertThrows(AuthClient.AuthException.class, () -> client.login("kasun", "bad-password"));
                assertEquals("Wrong username or password", wrong.getMessage());

                String captured = AuthClient.loginFrame("kasun", "kasun-pass", AuthClient.newNonce(), System.currentTimeMillis());
                client.send(captured);
                AuthClient.AuthException replay = assertThrows(AuthClient.AuthException.class, () -> client.send(captured));
                assertTrue(replay.getMessage().contains("replay"), replay.getMessage());
                String stale = AuthClient.loginFrame("kasun", "kasun-pass", AuthClient.newNonce(), System.currentTimeMillis() - 180_000);
                assertTrue(assertThrows(AuthClient.AuthException.class, () -> client.send(stale)).getMessage().contains("older than 120 s"));

                AuthClient untrusted = new AuthClient(SSLContext.getDefault(), "127.0.0.1", loopback, port);
                assertThrows(SSLHandshakeException.class, () -> untrusted.login("kasun", "kasun-pass"), "default trust store rejects the self-signed certificate");
            } finally {
                server.close();
            }
        }
    }
}
