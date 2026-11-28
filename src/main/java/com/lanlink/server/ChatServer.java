package com.lanlink.server;

import com.lanlink.nio.NioChatServer;
import com.lanlink.nio.ServerMonitor;
import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;
import com.lanlink.security.TlsContexts;
import com.lanlink.security.TokenStore;
import com.lanlink.tcp.ReceiptTracker;
import com.lanlink.udp.HeartbeatMonitor;
import com.lanlink.udp.UdpHeartbeatServer;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Transport entry point. "nio" delegates to {@link NioChatServer} (the default chat server);
 * "classic"/"tcp" (thread per client) and "tls" (full-TLS chat) are kept as comparison modes.
 */
public final class ChatServer {
    private static final Set<Peer> PEERS = ConcurrentHashMap.newKeySet();
    public static final int MAX_CLIENTS = 256;
    private static final Map<Integer, Runnable> STOP_HANDLERS = new ConcurrentHashMap<>();
    private static final ReceiptTracker RECEIPTS = new ReceiptTracker();
    private static volatile boolean rosterDirty;
    private ChatServer() { }

    public static boolean stop(int port) { Runnable stop = STOP_HANDLERS.get(port); if (stop == null) return false; stop.run(); return true; }
    public static void registerStopHandler(int port, Runnable stop) { STOP_HANDLERS.put(port, stop); }
    public static void unregisterStopHandler(int port, Runnable stop) { STOP_HANDLERS.remove(port, stop); }

    public static void start(String mode, int port) throws Exception {
        start(mode, null, port);
    }

    public static void start(String mode, String bindHost, int port) throws Exception {
        String selected = mode.toLowerCase(Locale.ROOT);
        if (selected.equals("tcp")) selected = "classic";
        if (selected.equals("nio")) { new NioChatServer(bindHost, port, TokenStore.shared()).run(); return; }
        boolean tls = selected.equals("tls");
        if (!selected.equals("classic") && !tls) throw new IllegalArgumentException("mode: classic | nio | tls");
        ServerSocket server;
        if (tls) {
            SSLContext context = TlsContexts.serverFromSettings(); // key store -> KeyManagerFactory -> SSLContext (shared with the auth service)
            SSLServerSocket secure = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
            secure.setEnabledProtocols(TlsContexts.modernProtocols(secure.getSupportedProtocols()));
            server = secure;
        } else server = new ServerSocket();
        InetSocketAddress bindAddress = bindAddress(bindHost, port);
        server.setReuseAddress(true); server.bind(bindAddress, MAX_CLIENTS);
        UdpHeartbeatServer udp = UdpHeartbeatServer.start(bindAddress.getAddress(), port + 1);
        ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor(task -> { Thread thread = new Thread(task, "synq-typing-expiry"); thread.setDaemon(true); return thread; });
        expiry.scheduleAtFixedRate(ChatServer::expireClassicTyping, 1, 1, TimeUnit.SECONDS);
        expiry.scheduleAtFixedRate(ChatServer::flushRoster, 500, 500, TimeUnit.MILLISECONDS);
        expiry.scheduleAtFixedRate(ChatServer::checkPresence, 1, 1, TimeUnit.SECONDS);
        ScheduledExecutorService monitor = ServerMonitor.start(tls ? "tls" : "tcp", ChatServer::joinedCount);
        String advertised = server.getInetAddress().isAnyLocalAddress() ? InetAddress.getLocalHost().getHostAddress() : server.getInetAddress().getHostAddress();
        System.out.println("SYNQ " + (tls ? "TLS" : "TCP") + " listening on " + advertised + ":" + port + " UDP " + (port + 1));
        // Thread-per-client model: the pool grows to one worker per connected client (up to MAX_CLIENTS).
        // A SynchronousQueue hands each client straight to a thread instead of parking it behind busy workers.
        AtomicInteger workerNumber = new AtomicInteger();
        ThreadPoolExecutor workers = new ThreadPoolExecutor(8, MAX_CLIENTS, 60L, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> { Thread thread = new Thread(task, "synq-client-worker-" + workerNumber.incrementAndGet()); thread.setDaemon(true); return thread; }, new ThreadPoolExecutor.AbortPolicy());
        Runnable stopServer = () -> { try { server.close(); } catch (IOException ignored) { } udp.close(); expiry.shutdownNow(); monitor.shutdownNow(); workers.shutdownNow(); };
        STOP_HANDLERS.put(port, stopServer);
        Thread shutdown = new Thread(stopServer, "synq-server-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            while (true) {
                Socket socket; try { socket = server.accept(); } catch (SocketException ex) { if (server.isClosed()) break; throw ex; }
                if (PEERS.size() >= MAX_CLIENTS) { socket.close(); System.err.println("Connection rejected: client limit reached"); continue; }
                socket.setTcpNoDelay(true); socket.setKeepAlive(true);
                Peer peer = new Peer(socket); PEERS.add(peer);
                try { workers.execute(() -> acceptPeer(peer, tls)); }
                catch (RejectedExecutionException ex) { PEERS.remove(peer); peer.close(); System.err.println("Connection rejected: worker pool is full"); }
            }
        } finally {
            expiry.shutdownNow(); monitor.shutdownNow(); workers.shutdownNow(); server.close(); udp.close();
            STOP_HANDLERS.remove(port, stopServer);
            try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch (IllegalStateException ignored) { }
        }
    }

    public static InetSocketAddress bindAddress(String host, int port) throws UnknownHostException {
        return host == null || host.isBlank() || host.equals("0.0.0.0") ? new InetSocketAddress(port) : new InetSocketAddress(InetAddress.getByName(host), port);
    }

    private static int joinedCount() { int count = 0; for (Peer peer : PEERS) if (peer.name != null) count++; return count; }

    private static void acceptPeer(Peer peer, boolean tls) {
        if (tls) try {
            SSLSocket secure = (SSLSocket) peer.socket; secure.startHandshake();
            System.out.println("TLS handshake accepted remote=" + secure.getRemoteSocketAddress() + " protocol=" + secure.getSession().getProtocol() + " cipher=" + secure.getSession().getCipherSuite());
        } catch (IOException ex) { System.err.println("TLS handshake rejected remote=" + peer.socket.getRemoteSocketAddress() + " reason=" + ex.getMessage()); peer.close(); PEERS.remove(peer); return; }
        handle(peer);
    }

    private static void handle(Peer peer) {
        try {
            while (true) {
                String[] fields = Protocol.fields(Protocol.read(peer.in));
                switch (fields[0]) {
                    case "JOIN" -> {
                        // Comparison modes do not use the login service: an optional token field is accepted and ignored.
                        if (peer.name != null || fields.length < 2 || fields.length > 3) throw new IOException("Invalid or duplicate JOIN");
                        peer.name = Protocol.dec(fields[1]);
                        if (peer.name.isBlank() || peer.name.length() > 24) throw new IOException("Invalid username");
                        Sessions.register(new Sessions.Session(peer.id, peer.name, peer.name, peer.socket.getInetAddress(), frame -> safeSend(peer, frame)));
                        HeartbeatMonitor.shared().sessionStarted(peer.id, System.currentTimeMillis());
                        Log.event("join", "Client connected id=" + peer.id + " name=" + peer.name + " remote=" + peer.socket.getRemoteSocketAddress() + " thread=" + Thread.currentThread().getName());
                        send(peer, "IDENTITY\t" + peer.id);
                        broadcast("NOTICE\t" + Protocol.enc(peer.name + " joined")); users();
                    }
                    case "CHAT" -> routeClassic(peer, fields);
                    case "TYPING_START" -> updateClassicTyping(peer, fields);
                    case "TYPING_STOP" -> stopClassicTyping(peer);
                    case Frames.READ -> { if (peer.name != null && fields.length == 2) RECEIPTS.markRead(fields[1], peer.id).flatMap(ChatServer::findPeer).ifPresent(sender -> safeSend(sender, Frames.READ + "\t" + fields[1] + "\t" + peer.id)); }
                    case Frames.TCP_PING -> send(peer, Frames.TCP_PONG + "\t" + (fields.length > 1 ? fields[1] : ""));
                    case Frames.ANNOUNCE_REQUEST -> send(peer, "ERROR\t" + Protocol.enc("LAN announcements need the integrated server and an admin login"));
                    case "LEAVE" -> { return; }
                    default -> send(peer, "ERROR\t" + Protocol.enc("Unknown command"));
                }
            }
        } catch (Exception ex) { if (!(ex instanceof EOFException)) System.err.println("Client ended: " + ex.getMessage()); }
        finally {
            stopClassicTyping(peer); PEERS.remove(peer); Sessions.unregister(peer.id); HeartbeatMonitor.shared().sessionEnded(peer.id); try { peer.socket.close(); } catch (IOException ignored) { }
            Log.event("leave", "Client disconnected id=" + peer.id + " thread=" + Thread.currentThread().getName());
            if (peer.name != null) { broadcast("NOTICE\t" + Protocol.enc(peer.name + " left")); users(); }
        }
    }

    private static void routeClassic(Peer sender, String[] fields) throws IOException {
        if (sender.name == null) throw new IOException("Join first");
        stopClassicTyping(sender);
        if (fields.length < 3) { send(sender, "ERROR\t" + Protocol.enc("Choose at least one recipient")); return; }
        String message = Protocol.dec(fields[1]); if (message.getBytes(StandardCharsets.UTF_8).length > 60000) { send(sender, "ERROR\t" + Protocol.enc("Message exceeds the supported size")); return; }
        boolean all = fields[2].equals("*"); Set<String> targets = new LinkedHashSet<>();
        if (all && fields.length != 3) { send(sender, "ERROR\t" + Protocol.enc("Broadcast cannot include additional recipients")); return; }
        if (!all) for (int i = 2; i < fields.length; i++) {
            String id = fields[i]; if (id.isBlank() || findPeer(id).isEmpty()) { send(sender, "ERROR\t" + Protocol.enc("Recipient is not connected")); return; } targets.add(id);
        }
        String messageId = UUID.randomUUID().toString();
        StringBuilder event = new StringBuilder("CHAT\t").append(messageId).append('\t').append(sender.id).append('\t')
                .append(Protocol.enc(sender.name)).append('\t').append(System.currentTimeMillis()).append('\t').append(Protocol.enc(message));
        if (all) event.append("\t*"); else for (String id : targets) event.append('\t').append(id);
        String frame = event.toString();
        int delivered = 0; List<String> written = new ArrayList<>();
        for (Peer peer : PEERS) if (peer == sender || peer.name != null && (all || targets.contains(peer.id))) try { send(peer, frame); if (peer != sender) { delivered++; written.add(peer.id); } }
        catch (IOException ex) { peer.close(); }
        RECEIPTS.track(messageId, sender.id, written);
        send(sender, "MESSAGE_ACCEPTED\t" + messageId + "\t" + delivered);
        // M1: blocking writes above have returned, so every recipient copy is in its socket: tell the sender (✓).
        send(sender, Frames.DELIVERED + "\t" + messageId + "\t" + delivered);
        Log.event("chat", "CHAT routed id=" + messageId + " sender=" + sender.id + " recipients=" + delivered + " broadcast=" + all + " thread=" + Thread.currentThread().getName());
    }

    private static void updateClassicTyping(Peer sender, String[] fields) {
        Set<String> next = new HashSet<>();
        if (fields.length > 1 && fields[1].equals("*")) PEERS.stream().filter(peer -> peer != sender && peer.name != null).forEach(peer -> next.add(peer.id));
        else for (int i = 1; i < fields.length; i++) { String targetId = fields[i]; PEERS.stream().filter(peer -> peer.id.equals(targetId) && peer != sender && peer.name != null).findFirst().ifPresent(peer -> next.add(peer.id)); }
        Set<String> previous = new HashSet<>(sender.typingTargets);
        boolean all = fields.length > 1 && fields[1].equals("*"); boolean scopeChanged = sender.typingBroadcast != all; boolean targetsChanged = !previous.equals(next) || scopeChanged;
        for (String id : previous) if (!next.contains(id) || scopeChanged) findPeer(id).ifPresent(peer -> safeSend(peer, "TYPING_STOP\t" + sender.id));
        for (String id : next) if (!previous.contains(id) || targetsChanged) findPeer(id).ifPresent(peer -> safeSend(peer, typingStartFrame(sender, all, next)));
        sender.typingTargets.clear(); sender.typingTargets.addAll(next); sender.typingBroadcast = fields.length > 1 && fields[1].equals("*"); sender.lastTypingAt = System.currentTimeMillis();
    }

    private static void stopClassicTyping(Peer sender) {
        Set<String> previous = new HashSet<>(sender.typingTargets); sender.typingTargets.clear(); sender.typingBroadcast = false; sender.lastTypingAt = 0;
        for (String id : previous) findPeer(id).ifPresent(peer -> safeSend(peer, "TYPING_STOP\t" + sender.id));
    }
    private static void expireClassicTyping() {
        long now = System.currentTimeMillis();
        for (Peer peer : PEERS) if (!peer.typingTargets.isEmpty() && now - peer.lastTypingAt > 5000) stopClassicTyping(peer);
    }
    private static String typingStartFrame(Peer sender, boolean all, Set<String> targets) {
        StringBuilder frame = new StringBuilder("TYPING_START\t").append(sender.id).append('\t').append(Protocol.enc(sender.name));
        if (all) frame.append("\t*"); else for (String id : targets) frame.append('\t').append(id);
        return frame.toString();
    }
    private static Optional<Peer> findPeer(String id) { return PEERS.stream().filter(peer -> peer.id.equals(id) && peer.name != null).findFirst(); }
    private static void safeSend(Peer peer, String message) { try { send(peer, message); } catch (IOException ex) { try { peer.socket.close(); } catch (IOException ignored) { } } }
    private static void send(Peer peer, String message) throws IOException { synchronized (peer) { peer.out.write(Protocol.frame(message)); peer.out.flush(); } }
    private static void broadcast(String message) { for (Peer peer : PEERS) if (peer.name != null) safeSend(peer, message); }
    /** Marks the roster as changed; the scheduler sends one USERS frame per 500 ms burst. */
    private static void users() { rosterDirty = true; }
    private static void flushRoster() {
        if (!rosterDirty) return;
        rosterDirty = false;
        StringBuilder frame = new StringBuilder("USERS");
        for (Peer peer : PEERS) if (peer.name != null) frame.append('\t').append(peer.id).append('\t').append(Protocol.enc(peer.name)).append('\t').append(peer.away ? "away" : "online");
        broadcast(frame.toString());
    }
    /** M2: a session with no UDP heartbeat for 10 s is shown as away. */
    private static void checkPresence() {
        long now = System.currentTimeMillis();
        for (Peer peer : PEERS) {
            if (peer.name == null) continue;
            boolean away = HeartbeatMonitor.shared().isAway(peer.id, now);
            if (away != peer.away) { peer.away = away; rosterDirty = true; Log.info("PRESENCE " + peer.name + " is now " + (away ? "AWAY" : "ONLINE")); }
        }
    }

    private static final class Peer {
        final String id = UUID.randomUUID().toString(); final Socket socket; final DataInputStream in; final OutputStream out;
        final Set<String> typingTargets = ConcurrentHashMap.newKeySet(); volatile long lastTypingAt; volatile boolean typingBroadcast, away; volatile String name;
        Peer(Socket socket) throws IOException { this.socket = socket; in = new DataInputStream(socket.getInputStream()); out = socket.getOutputStream(); }
        void close() { try { socket.close(); } catch (IOException ignored) { } }
    }
}
