package com.lanlink.nio;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;
import com.lanlink.security.Role;
import com.lanlink.security.TokenStore;
import com.lanlink.server.ChatServer;
import com.lanlink.server.Log;
import com.lanlink.server.Sessions;
import com.lanlink.tcp.ReceiptTracker;
import com.lanlink.udp.HeartbeatMonitor;
import com.lanlink.udp.LanNotice;
import com.lanlink.udp.MulticastAnnouncer;
import com.lanlink.udp.UdpHeartbeatServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Default SYNQ chat server: ONE selector thread multiplexes every client connection.
 *
 * Rules that keep it correct:
 *  - channels are non-blocking, so read() and write() return immediately;
 *  - each peer keeps an input buffer for partial frames and an output queue for partial writes;
 *  - only the selector thread touches peers, keys and buffers. Other threads (file service,
 *    UDP, timers) hand work over with {@link #execute(Runnable)}.
 */
public final class NioChatServer {
    public static final int MAX_CLIENTS = 256;
    private static final int ACCEPT_BACKLOG = 512; // load tests open many connections at once
    private static final long ROSTER_BATCH_MILLIS = 500;
    private static final long TYPING_EXPIRY_MILLIS = 5000;

    private final String bindHost;
    private final int port;
    private final TokenStore tokens;
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final ReceiptTracker receipts = new ReceiptTracker();
    private final HeartbeatMonitor heartbeats = HeartbeatMonitor.shared();
    private volatile MulticastAnnouncer announcer;
    /** Joined sessions by id, in join order. Selector thread only. */
    private final Map<String, NioPeer> joined = new LinkedHashMap<>();
    private volatile Selector selector;
    private volatile boolean stopped;
    private volatile int joinedClients;
    private int openConnections;
    private boolean rosterDirty;
    private long lastRosterAt;
    private long lastHousekeepingAt;

    /** @param tokens session tokens issued by the TLS auth service; JOIN must present one of them */
    public NioChatServer(String bindHost, int port, TokenStore tokens) {
        this.bindHost = bindHost;
        this.port = port;
        this.tokens = tokens;
    }

    public int joinedClients() {
        return joinedClients;
    }

    /** Enables admin LAN announcements (M2 multicast); call before run(). */
    public void setAnnouncer(MulticastAnnouncer announcer) {
        this.announcer = announcer;
    }

    /** Runs a task on the selector thread. Safe to call from any thread. */
    public void execute(Runnable task) {
        tasks.add(task);
        Selector current = selector;
        if (current != null) current.wakeup(); // interrupt select() so the task runs promptly
    }

    public void run() throws Exception {
        Selector selector = Selector.open();
        this.selector = selector;
        ServerSocketChannel server = ServerSocketChannel.open();
        server.configureBlocking(false);
        server.bind(ChatServer.bindAddress(bindHost, port), ACCEPT_BACKLOG);
        server.register(selector, SelectionKey.OP_ACCEPT);
        UdpHeartbeatServer udp = UdpHeartbeatServer.start(((InetSocketAddress) server.getLocalAddress()).getAddress(), port + 1);
        ScheduledExecutorService monitor = ServerMonitor.start("nio", this::joinedClients);
        Log.info("SYNQ NIO listening on " + server.getLocalAddress() + " UDP " + (port + 1)
                + " (all clients served by selector thread '" + Thread.currentThread().getName() + "')");

        Runnable stopServer = () -> {
            stopped = true;
            try { server.close(); } catch (IOException ignored) { }
            udp.close();
            selector.wakeup();
        };
        Thread shutdown = new Thread(stopServer, "synq-nio-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        ChatServer.registerStopHandler(port, stopServer);
        try {
            while (!stopped && selector.isOpen()) {
                try {
                    selector.select(250); // block until a channel is ready, a task arrives, or 250 ms pass
                    if (stopped || !selector.isOpen()) break;
                    runQueuedTasks();
                    Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
                    while (keys.hasNext()) {
                        SelectionKey key = keys.next();
                        keys.remove();
                        try {
                            if (key.isAcceptable()) accept(server);
                            else {
                                if (key.isReadable()) read(key);
                                if (key.isValid() && key.isWritable()) write(key);
                            }
                        } catch (Exception ex) {
                            if (key.attachment() instanceof NioPeer peer) drop(peer);
                        }
                    }
                    housekeeping();
                } catch (ClosedSelectorException ex) {
                    break;
                }
            }
        } finally {
            monitor.shutdownNow();
            if (selector.isOpen()) {
                for (SelectionKey key : new ArrayList<>(selector.keys())) if (key.attachment() instanceof NioPeer peer) drop(peer);
            }
            server.close();
            udp.close();
            selector.close();
            ChatServer.unregisterStopHandler(port, stopServer);
            try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch (IllegalStateException ignored) { }
        }
    }

    private void runQueuedTasks() {
        Runnable task;
        while ((task = tasks.poll()) != null) {
            try { task.run(); } catch (RuntimeException ex) { Log.warn("NIO task failed: " + ex); }
        }
    }

    private void accept(ServerSocketChannel server) throws IOException {
        SocketChannel channel = server.accept(); // non-blocking: null if the connection already went away
        if (channel == null) return;
        if (openConnections >= MAX_CLIENTS) {
            channel.close();
            Log.warn("NIO connection rejected: client limit reached");
            return;
        }
        channel.configureBlocking(false);
        channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
        channel.setOption(StandardSocketOptions.SO_KEEPALIVE, true);
        NioPeer peer = new NioPeer(channel, ((InetSocketAddress) channel.getRemoteAddress()).getAddress());
        channel.register(selector, SelectionKey.OP_READ, peer); // from now on the selector reports when it has data
        openConnections++;
        Log.event("nio-accept", "NIO accepted remote=" + channel.getRemoteAddress() + " thread=" + Thread.currentThread().getName());
    }

    private void read(SelectionKey key) throws IOException {
        NioPeer peer = (NioPeer) key.attachment();
        int count = peer.channel.read(peer.input); // returns at once with whatever bytes the kernel holds
        if (count < 0) { // -1 = the client closed its side of the connection
            drop(peer);
            return;
        }
        List<String> frames;
        try {
            frames = FrameDecoder.drain(peer.input);
        } catch (IOException invalidFrame) {
            drop(peer);
            return;
        }
        for (String frame : frames) {
            if (peer.closed) return;
            process(peer, frame);
        }
    }

    private void write(SelectionKey key) throws IOException {
        NioPeer peer = (NioPeer) key.attachment();
        while (!peer.output.isEmpty()) {
            NioPeer.Outgoing next = peer.output.peek();
            peer.channel.write(next.buffer()); // may accept only part of the buffer
            if (next.buffer().hasRemaining()) return; // socket send buffer is full: keep OP_WRITE, finish later
            peer.output.poll();
            if (next.delivery() != null) settle(next.delivery(), true); // this recipient's copy is fully written
        }
        key.interestOps(key.interestOps() & ~SelectionKey.OP_WRITE); // queue empty: stop waiting for write readiness
        if (peer.closeAfterFlush) drop(peer);
    }

    private void process(NioPeer peer, String frame) {
        if (peer.closeAfterFlush) return; // rejected connection: ignore anything else it sends
        String[] fields = Protocol.fields(frame);
        switch (fields[0]) {
            case "JOIN" -> join(peer, fields);
            case "CHAT" -> { if (peer.name != null) route(peer, fields); }
            case "TYPING_START" -> { if (peer.name != null) updateTyping(peer, fields); }
            case "TYPING_STOP" -> stopTyping(peer);
            case Frames.READ -> { if (peer.name != null && fields.length == 2) forwardRead(peer, fields[1]); }
            case Frames.TCP_PING -> send(peer, Frames.TCP_PONG + "\t" + (fields.length > 1 ? fields[1] : ""));
            case Frames.ANNOUNCE_REQUEST -> { if (peer.name != null && fields.length == 2) announce(peer, Protocol.dec(fields[1])); }
            case "LEAVE" -> drop(peer);
            default -> { }
        }
    }

    /** M5 + M2: only a session whose token carries the ADMIN role may multicast a LAN announcement. */
    private void announce(NioPeer peer, String text) {
        MulticastAnnouncer multicast = announcer;
        if (multicast == null) { error(peer, "LAN announcements are not enabled on this server"); return; }
        if (peer.role != Role.ADMIN) {
            Log.info("ANNOUNCE rejected user=" + peer.username + " role=" + peer.role + " (admin role required)");
            error(peer, "Only admins can send LAN announcements");
            return;
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty() || trimmed.length() > LanNotice.MAX_TEXT) { error(peer, "Announcement must be 1-" + LanNotice.MAX_TEXT + " characters"); return; }
        multicast.announce(peer.username, trimmed); // sent by the announcer's own thread, never blocks the selector
        send(peer, "NOTICE\t" + Protocol.enc("LAN announcement multicast to " + multicast.group().getAddress().getHostAddress() + ":" + multicast.group().getPort()));
    }

    /** M1: a recipient displayed a message; tell its sender (only real recipients, once each). */
    private void forwardRead(NioPeer reader, String messageId) {
        receipts.markRead(messageId, reader.id).ifPresent(senderId ->
                sendTo(senderId, Frames.READ + "\t" + messageId + "\t" + reader.id));
    }

    /** One recipient copy finished (written=true) or was abandoned; DELIVERED goes out when none are pending. */
    private void settle(Delivery delivery, boolean written) {
        if (written) delivery.written++;
        if (--delivery.pending > 0) return;
        send(delivery.sender, Frames.DELIVERED + "\t" + delivery.messageId + "\t" + delivery.written);
        Log.event("receipt", "DELIVERED id=" + delivery.messageId + " written=" + delivery.written + " to sender=" + delivery.sender.id);
    }

    private void join(NioPeer peer, String[] fields) {
        if (peer.name != null || fields.length < 2 || fields.length > 3) {
            drop(peer);
            return;
        }
        String requested = Protocol.dec(fields[1]);
        // M5: only a token issued by the TLS login service (and bound to this client's IP) may join.
        TokenStore.Result check = fields.length == 3 ? tokens.validate(fields[2], peer.address)
                : new TokenStore.Result(null, "no session token (log in through the TLS service first)");
        if (!check.ok()) {
            Log.info("NIO JOIN rejected remote=" + peer.address.getHostAddress() + " reason=" + check.problem());
            reject(peer, "Login required: " + check.problem());
            return;
        }
        String username = check.grant().username();
        // Display name is the account name; "account#label" is allowed so one account can run several sessions (LoadBot).
        String name = requested.equals(username) || requested.startsWith(username + "#") && requested.length() <= 24 ? requested : username;
        peer.name = name;
        peer.username = username;
        peer.role = check.grant().role();
        joined.put(peer.id, peer);
        joinedClients = joined.size();
        heartbeats.sessionStarted(peer.id, System.currentTimeMillis()); // first heartbeat due within 10 s
        // Other threads (file service, admin tools) reach this client through the task queue.
        Sessions.register(new Sessions.Session(peer.id, name, username, peer.address, frame -> execute(() -> send(peer, frame))));
        Log.event("join", "NIO client joined id=" + peer.id + " name=" + peer.name + " role=" + peer.role + " thread=" + Thread.currentThread().getName());
        send(peer, "IDENTITY\t" + peer.id);
        broadcast("NOTICE\t" + Protocol.enc(peer.name + " joined"));
        rosterDirty = true;
    }

    private void route(NioPeer sender, String[] fields) {
        stopTyping(sender);
        if (fields.length < 3) { error(sender, "Choose at least one recipient"); return; }
        String message = Protocol.dec(fields[1]);
        if (message.getBytes(StandardCharsets.UTF_8).length > 60000) { error(sender, "Message exceeds the supported size"); return; }
        boolean all = fields[2].equals("*");
        if (all && fields.length != 3) { error(sender, "Broadcast cannot include additional recipients"); return; }
        Set<String> targets = new LinkedHashSet<>();
        if (!all) {
            for (int i = 2; i < fields.length; i++) {
                String id = fields[i];
                if (id.isBlank() || !joined.containsKey(id)) { error(sender, "Recipient is not connected"); return; }
                targets.add(id);
            }
        }
        String messageId = UUID.randomUUID().toString();
        StringBuilder event = new StringBuilder("CHAT\t").append(messageId).append('\t').append(sender.id).append('\t')
                .append(Protocol.enc(sender.name)).append('\t').append(System.currentTimeMillis()).append('\t').append(Protocol.enc(message));
        if (all) event.append("\t*");
        else for (String id : targets) event.append('\t').append(id);
        String frame = event.toString();
        List<NioPeer> recipients = new ArrayList<>();
        for (NioPeer peer : joined.values()) if (peer != sender && (all || targets.contains(peer.id))) recipients.add(peer);
        int delivered = recipients.size();
        receipts.track(messageId, sender.id, recipients.stream().map(peer -> peer.id).toList());
        Delivery delivery = new Delivery(messageId, sender, delivered);
        send(sender, frame); // the sender's own copy carries the server-issued id and timestamp
        for (NioPeer peer : recipients) send(peer, frame, delivery);
        send(sender, "MESSAGE_ACCEPTED\t" + messageId + "\t" + delivered);
        if (delivered == 0) send(sender, Frames.DELIVERED + "\t" + messageId + "\t0"); // nobody else online: report at once
        Log.event("chat", "NIO CHAT routed id=" + messageId + " sender=" + sender.id + " recipients=" + delivered + " broadcast=" + all);
    }

    private void updateTyping(NioPeer sender, String[] fields) {
        boolean all = fields.length > 1 && fields[1].equals("*");
        Set<String> next = new HashSet<>();
        if (all) {
            for (NioPeer peer : joined.values()) if (peer != sender) next.add(peer.id);
        } else {
            for (int i = 1; i < fields.length; i++) {
                NioPeer peer = joined.get(fields[i]);
                if (peer != null && peer != sender) next.add(peer.id);
            }
        }
        Set<String> previous = new HashSet<>(sender.typingTargets);
        boolean scopeChanged = sender.typingBroadcast != all;
        boolean targetsChanged = !previous.equals(next) || scopeChanged;
        for (String id : previous) if (!next.contains(id) || scopeChanged) sendTo(id, "TYPING_STOP\t" + sender.id);
        for (String id : next) if (!previous.contains(id) || targetsChanged) sendTo(id, typingStartFrame(sender, all, next));
        sender.typingTargets.clear();
        sender.typingTargets.addAll(next);
        sender.typingBroadcast = all;
        sender.lastTypingAt = System.currentTimeMillis();
    }

    private String typingStartFrame(NioPeer sender, boolean all, Set<String> targets) {
        StringBuilder frame = new StringBuilder("TYPING_START\t").append(sender.id).append('\t').append(Protocol.enc(sender.name));
        if (all) frame.append("\t*");
        else for (String id : targets) frame.append('\t').append(id);
        return frame.toString();
    }

    private void stopTyping(NioPeer sender) {
        Set<String> previous = new HashSet<>(sender.typingTargets);
        sender.typingTargets.clear();
        sender.typingBroadcast = false;
        sender.lastTypingAt = 0;
        for (String id : previous) sendTo(id, "TYPING_STOP\t" + sender.id);
    }

    /** Periodic work on the selector thread: typing expiry and batched roster updates. */
    private void housekeeping() {
        long now = System.currentTimeMillis();
        if (now - lastHousekeepingAt >= 250) {
            lastHousekeepingAt = now;
            for (NioPeer peer : new ArrayList<>(joined.values())) {
                if (!peer.typingTargets.isEmpty() && now - peer.lastTypingAt > TYPING_EXPIRY_MILLIS) stopTyping(peer);
                // M2: presence follows the UDP heartbeats (the TCP connection may still be open while UDP is lost)
                boolean away = heartbeats.isAway(peer.id, now);
                if (away != peer.away) {
                    peer.away = away;
                    rosterDirty = true;
                    Log.info("PRESENCE " + peer.name + " is now " + (away ? "AWAY (no UDP heartbeat for " + HeartbeatMonitor.AWAY_AFTER_MILLIS / 1000 + " s)" : "ONLINE (heartbeats resumed)"));
                }
            }
        }
        // Batching: 200 joins in a burst cause a few USERS frames instead of 200 x 200.
        if (rosterDirty && now - lastRosterAt >= ROSTER_BATCH_MILLIS) {
            rosterDirty = false;
            lastRosterAt = now;
            StringBuilder frame = new StringBuilder("USERS");
            for (NioPeer peer : joined.values()) {
                frame.append('\t').append(peer.id).append('\t').append(Protocol.enc(peer.name)).append('\t').append(peer.away ? "away" : "online");
            }
            broadcast(frame.toString());
        }
    }

    private void sendTo(String sessionId, String frame) {
        NioPeer peer = joined.get(sessionId);
        if (peer != null) send(peer, frame);
    }

    private void broadcast(String frame) {
        for (NioPeer peer : joined.values()) send(peer, frame);
    }

    private void error(NioPeer peer, String message) {
        send(peer, "ERROR\t" + Protocol.enc(message));
    }

    /** Sends an error, then closes the connection once the error frame has been written (see write()). */
    private void reject(NioPeer peer, String message) {
        error(peer, message);
        peer.closeAfterFlush = true;
    }

    /** Queues a frame and asks the selector for write readiness. Selector thread only. */
    void send(NioPeer peer, String frame) {
        send(peer, frame, null);
    }

    private void send(NioPeer peer, String frame, Delivery delivery) {
        SelectionKey key = peer.closed ? null : peer.channel.keyFor(selector);
        if (key == null || !key.isValid()) {
            if (delivery != null) settle(delivery, false);
            return;
        }
        try {
            peer.output.add(new NioPeer.Outgoing(ByteBuffer.wrap(Protocol.frame(frame)), delivery));
        } catch (IOException tooLarge) {
            Log.warn("NIO frame not sent: " + tooLarge.getMessage());
            if (delivery != null) settle(delivery, false);
            return;
        }
        key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
    }

    private void drop(NioPeer peer) {
        if (peer.closed) return;
        peer.closed = true;
        stopTyping(peer);
        try { peer.channel.close(); } catch (IOException ignored) { } // also cancels the selection key
        List<Delivery> abandoned = new ArrayList<>();
        for (NioPeer.Outgoing unsent : peer.output) if (unsent.delivery() != null) abandoned.add(unsent.delivery());
        peer.output.clear();
        for (Delivery delivery : abandoned) settle(delivery, false); // copies that never reached this peer
        openConnections--;
        boolean wasJoined = joined.remove(peer.id) != null;
        joinedClients = joined.size();
        Sessions.unregister(peer.id);
        heartbeats.sessionEnded(peer.id);
        Log.event("leave", "NIO client disconnected id=" + peer.id + " thread=" + Thread.currentThread().getName());
        if (wasJoined) {
            broadcast("NOTICE\t" + Protocol.enc(peer.name + " left"));
            rosterDirty = true;
        }
    }
}
