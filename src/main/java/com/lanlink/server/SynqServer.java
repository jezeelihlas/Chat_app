package com.lanlink.server;

import com.lanlink.nio.NioChatServer;
import com.lanlink.security.AuthServer;
import com.lanlink.security.ReplayGuard;
import com.lanlink.security.TlsContexts;
import com.lanlink.security.TokenStore;
import com.lanlink.security.UserStore;

import com.lanlink.transfer.FileTransferServer;
import com.lanlink.transfer.TransferRegistry;
import com.lanlink.udp.HeartbeatMonitor;
import com.lanlink.udp.MulticastAnnouncer;

import javax.net.ssl.SSLContext;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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
 *   multicast discovery + LAN announcements (230.0.0.50:5003, M2)
 *   TCP file service (5002, M3)
 * Settings: -Dsynq.auth.port, -Dsynq.users (account file), -Dsynq.admins=name1,name2,
 *           -Dsynq.multicast=group:port, -Dsynq.server.name.
 */
public final class SynqServer {
    public static final Duration LOGIN_WINDOW = Duration.ofSeconds(120);

    private SynqServer() { }

    private static String hostName() {
        try { return InetAddress.getLocalHost().getHostName(); } catch (Exception ex) { return "this computer"; }
    }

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

        int filePort = chatPort + 2;
        NioChatServer chat = new NioChatServer(bindHost, chatPort, tokens);
        InetSocketAddress group = MulticastAnnouncer.groupFromSettings();
        String serverName = System.getProperty("synq.server.name", "SYNQ on " + hostName());
        MulticastAnnouncer announcer = null;
        try {
            announcer = MulticastAnnouncer.start(group, serverName, authPort, chatPort, filePort);
            chat.setAnnouncer(announcer);
        } catch (Exception ex) {
            Log.warn("Multicast discovery disabled: " + ex.getMessage() + " (clients can still type the server IP)");
        }

        Log.info("SYNQ integrated server '" + serverName + "'");
        Log.info(String.format("  %-26s %s", "TLS login (M5)", "TCP " + authPort + "  accounts=" + users.size() + " file=" + userFile.toAbsolutePath()
                + " admins=" + (admins.isEmpty() ? "(none: set -Dsynq.admins=...)" : admins)));
        Log.info(String.format("  %-26s %s", "NIO chat (M4, M1 receipts)", "TCP " + chatPort + "  token required on JOIN"));
        Log.info(String.format("  %-26s %s", "UDP heartbeat/ping (M2)", "UDP " + (chatPort + 1) + "  away after " + HeartbeatMonitor.AWAY_AFTER_MILLIS / 1000 + " s without heartbeat"));
        Log.info(String.format("  %-26s %s", "Multicast (M2)", announcer == null ? "disabled"
                : group.getAddress().getHostAddress() + ":" + group.getPort() + "  ANNOUNCE every 2 s, TTL 1"));
        TransferRegistry registry = TransferRegistry.fromSettings();
        long chunkDelay = Long.getLong("synq.demo.chunkDelayMs", 0);
        FileTransferServer files = FileTransferServer.start(bindHost, filePort, tokens, registry, chunkDelay);
        Log.info(String.format("  %-26s %s", "File service (M3)", "TCP " + filePort + "  pool of 4 workers, max 20 MB, SHA-256 verified"
                + (registry.unsynchronizedDemo() ? "  [DEMO: registry UNSYNCHRONIZED]" : "") + (chunkDelay > 0 ? "  [DEMO: " + chunkDelay + " ms per 64 KiB chunk]" : "")));
        try {
            chat.run(); // blocks until the server is stopped
        } finally {
            auth.close();
            files.close();
            if (announcer != null) announcer.close();
        }
    }
}
