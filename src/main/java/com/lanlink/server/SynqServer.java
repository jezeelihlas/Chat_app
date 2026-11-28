package com.lanlink.server;

import com.lanlink.nio.NioChatServer;
import com.lanlink.security.AuthServer;
import com.lanlink.security.ReplayGuard;
import com.lanlink.security.TlsContexts;
import com.lanlink.security.TokenStore;
import com.lanlink.security.UserStore;

import javax.net.ssl.SSLContext;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The integrated SYNQ server started by `server` / `server nio`:
 *   TLS auth (5443, M5) -> issues session tokens
 *   NIO chat (5000, M4) -> JOIN must carry a token
 *   UDP heartbeat/ping (5001, M2)
 * Settings: -Dsynq.auth.port, -Dsynq.users (account file), -Dsynq.admins=name1,name2.
 */
public final class SynqServer {
    public static final Duration LOGIN_WINDOW = Duration.ofSeconds(120);

    private SynqServer() { }

    public static void start(String bindHost, int chatPort) throws Exception {
        int authPort = Integer.getInteger("synq.auth.port", 5443);
        Path userFile = Path.of(System.getProperty("synq.users", "synq-users.db"));
        Set<String> admins = Arrays.stream(System.getProperty("synq.admins", "").split(","))
                .map(String::trim).filter(name -> !name.isEmpty()).map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());

        SSLContext tls;
        try {
            tls = TlsContexts.serverFromSettings();
        } catch (Exception ex) {
            throw new IllegalStateException("The integrated server needs the TLS login service. " + ex.getMessage()
                    + ". Or start `server tcp` for the no-login comparison mode.", ex);
        }
        UserStore users = new UserStore(userFile);
        TokenStore tokens = TokenStore.shared();
        AuthServer auth = AuthServer.start(bindHost, authPort, tls, users, tokens, new ReplayGuard(LOGIN_WINDOW), admins);

        Log.info("SYNQ integrated server");
        Log.info(String.format("  %-26s %s", "TLS login (M5)", "TCP " + authPort + "  accounts=" + users.size() + " file=" + userFile.toAbsolutePath()
                + " admins=" + (admins.isEmpty() ? "(none: set -Dsynq.admins=...)" : admins)));
        Log.info(String.format("  %-26s %s", "NIO chat (M4, M1 receipts)", "TCP " + chatPort + "  token required on JOIN"));
        Log.info(String.format("  %-26s %s", "UDP heartbeat/ping (M2)", "UDP " + (chatPort + 1)));
        try {
            new NioChatServer(bindHost, chatPort, tokens).run(); // blocks until the server is stopped
        } finally {
            auth.close();
        }
    }
}
