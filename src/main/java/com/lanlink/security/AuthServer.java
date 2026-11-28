package com.lanlink.security;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;
import com.lanlink.server.Log;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TLS login service (default port 5443). One short request per connection:
 *   REGISTER user pass                 -> REGISTERED user | AUTH_ERROR reason
 *   LOGIN user pass nonce timestamp    -> LOGIN_OK token expiresAt role user | AUTH_ERROR reason
 * Passwords only ever travel inside TLS and are stored as salted SHA-256 hashes.
 */
public final class AuthServer {
    private static final int SOCKET_TIMEOUT_MILLIS = 10_000;

    private final SSLServerSocket serverSocket;
    private final ExecutorService workers;
    private final UserStore users;
    private final TokenStore tokens;
    private final ReplayGuard replay;
    private final Set<String> admins;

    private AuthServer(SSLServerSocket serverSocket, UserStore users, TokenStore tokens, ReplayGuard replay, Set<String> admins) {
        this.serverSocket = serverSocket;
        this.users = users;
        this.tokens = tokens;
        this.replay = replay;
        this.admins = admins;
        AtomicInteger number = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(4, task -> {
            Thread thread = new Thread(task, "synq-auth-worker-" + number.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /** @param admins lower-case usernames that receive the ADMIN role at login */
    public static AuthServer start(String bindHost, int port, SSLContext context, UserStore users, TokenStore tokens,
                                   ReplayGuard replay, Set<String> admins) throws IOException {
        SSLServerSocket socket = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
        socket.setEnabledProtocols(TlsContexts.modernProtocols(socket.getSupportedProtocols()));
        socket.setReuseAddress(true);
        InetSocketAddress address = bindHost == null || bindHost.isBlank() || bindHost.equals("0.0.0.0")
                ? new InetSocketAddress(port) : new InetSocketAddress(InetAddress.getByName(bindHost), port);
        socket.bind(address, 50);
        AuthServer server = new AuthServer(socket, users, tokens, replay, admins);
        Thread acceptor = new Thread(server::acceptLoop, "synq-auth-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
        return server;
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public void close() {
        try { serverSocket.close(); } catch (IOException ignored) { }
        workers.shutdownNow();
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                SSLSocket client = (SSLSocket) serverSocket.accept();
                try {
                    workers.execute(() -> handle(client));
                } catch (RejectedExecutionException closing) {
                    client.close();
                }
            } catch (IOException ex) {
                if (!serverSocket.isClosed()) Log.warn("TLS auth accept failed: " + ex.getMessage());
            }
        }
    }

    private void handle(SSLSocket socket) {
        String remote = socket.getInetAddress().getHostAddress();
        try (socket) {
            socket.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
            socket.startHandshake(); // certificate + key exchange; everything after this line is encrypted
            Log.info("TLS auth handshake remote=" + remote + " protocol=" + socket.getSession().getProtocol()
                    + " cipher=" + socket.getSession().getCipherSuite());
            String[] request = Protocol.fields(Protocol.read(new DataInputStream(socket.getInputStream())));
            String reply = switch (request[0]) {
                case Frames.REGISTER -> register(request, remote);
                case Frames.LOGIN -> login(request, socket.getInetAddress(), remote);
                default -> error("Unknown request");
            };
            OutputStream out = socket.getOutputStream();
            out.write(Protocol.frame(reply));
            out.flush();
        } catch (SSLException ex) {
            Log.warn("TLS auth handshake rejected remote=" + remote + " reason=" + ex.getMessage());
        } catch (IOException | RuntimeException ex) {
            Log.warn("TLS auth request failed remote=" + remote + " reason=" + ex.getMessage());
        }
    }

    private String register(String[] fields, String remote) throws IOException {
        if (fields.length != 3) return error("Malformed REGISTER");
        String username = Protocol.dec(fields[1]);
        String password = Protocol.dec(fields[2]);
        try {
            if (!users.register(username, password)) return error("Username '" + username + "' is already taken");
        } catch (IllegalArgumentException invalid) {
            return error(invalid.getMessage());
        }
        Log.info("REGISTER ok user=" + username + " remote=" + remote + " (stored salt + SHA-256 hash only)");
        return Frames.REGISTERED + "\t" + Protocol.enc(username);
    }

    private String login(String[] fields, InetAddress address, String remote) {
        if (fields.length != 5) return error("Malformed LOGIN");
        String username = Protocol.dec(fields[1]);
        String password = Protocol.dec(fields[2]);
        String nonce = fields[3];
        long timestamp;
        try {
            timestamp = Long.parseLong(fields[4]);
        } catch (NumberFormatException ex) {
            return error("Malformed LOGIN timestamp");
        }
        long now = System.currentTimeMillis();
        // Replay check first: a reused nonce or an old timestamp is refused before the password is even looked at.
        ReplayGuard.Verdict verdict = replay.check(nonce, timestamp, now);
        if (verdict != ReplayGuard.Verdict.ACCEPTED) {
            Log.info("replay rejected user=" + username + " remote=" + remote + " reason=" + verdict
                    + " nonce=" + abbreviate(nonce) + " ageMs=" + (now - timestamp));
            return error(switch (verdict) {
                case REPLAYED_NONCE -> "Login rejected: this login request was already used (replay)";
                case STALE_TIMESTAMP -> "Login rejected: request is older than " + replay.windowSeconds() + " s (replay?) - check both computers' clocks";
                case FUTURE_TIMESTAMP -> "Login rejected: request timestamp is in the future - check both computers' clocks";
                default -> "Login rejected: malformed nonce";
            });
        }
        String canonical = users.verify(username, password);
        if (canonical == null) {
            Log.info("LOGIN failed user=" + username + " remote=" + remote);
            return error("Wrong username or password");
        }
        Role role = admins.contains(canonical.toLowerCase(Locale.ROOT)) ? Role.ADMIN : Role.USER;
        TokenStore.Grant grant = tokens.issue(canonical, role, address);
        long minutes = (grant.expiresAtMillis() - now) / 60_000;
        Log.info("LOGIN ok user=" + canonical + " role=" + role + " remote=" + remote + " token=" + abbreviate(grant.token())
                + " (bound to " + remote + ", valid " + minutes + " min)");
        return Frames.LOGIN_OK + "\t" + grant.token() + "\t" + grant.expiresAtMillis() + "\t" + role + "\t" + Protocol.enc(canonical);
    }

    private static String error(String reason) {
        return Frames.AUTH_ERROR + "\t" + Protocol.enc(reason);
    }

    private static String abbreviate(String value) {
        return value == null ? "null" : value.length() <= 8 ? value : value.substring(0, 8) + "...";
    }
}
