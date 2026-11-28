package com.lanlink.server;

import com.lanlink.protocol.Protocol;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** Classic, NIO and TLS transports sharing one framed chat protocol. */
public final class ChatServer {
    private static final Set<Peer> PEERS = ConcurrentHashMap.newKeySet();
    private static final Map<String, Long> HEARTBEATS = new ConcurrentHashMap<>();
    private static final Set<String> CONNECTED_IDS = ConcurrentHashMap.newKeySet();
    // UDP probes are only accepted from the address that owns the live TCP session.
    private static final Map<String, InetAddress> SESSION_ADDRESSES = new ConcurrentHashMap<>();
    private static final int MAX_CLIENTS = 256;
    private static final Map<Integer, Runnable> STOP_HANDLERS = new ConcurrentHashMap<>();
    private ChatServer() { }

    public static boolean stop(int port) { Runnable stop = STOP_HANDLERS.get(port); if (stop == null) return false; stop.run(); return true; }

    public static void start(String mode, int port) throws Exception {
        start(mode, null, port);
    }

    public static void start(String mode, String bindHost, int port) throws Exception {
        String selected = mode.toLowerCase(Locale.ROOT);
        if (selected.equals("tcp")) selected = "classic";
        if (selected.equals("nio")) { new NioServer(bindHost, port).run(); return; }
        boolean tls = selected.equals("tls");
        if (!selected.equals("classic") && !tls) throw new IllegalArgumentException("mode: classic | nio | tls");
        ServerSocket server;
        if (tls) {
            String store = System.getProperty("lanlink.keystore", "server.p12"), password = System.getProperty("lanlink.storepass", System.getenv("SYNQ_TLS_STOREPASS"));
            if (password == null) throw new IllegalArgumentException("Set -Dlanlink.storepass and provide server.p12");
            KeyStore keys = KeyStore.getInstance("PKCS12"); try (InputStream in = new FileInputStream(store)) { keys.load(in, password.toCharArray()); }
            KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); km.init(keys, password.toCharArray());
            SSLContext context = SSLContext.getInstance("TLS"); context.init(km.getKeyManagers(), null, new SecureRandom());
            SSLServerSocket secure = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
            secure.setEnabledProtocols(Arrays.stream(secure.getSupportedProtocols()).filter(p -> p.equals("TLSv1.3") || p.equals("TLSv1.2")).toArray(String[]::new));
            server = secure;
        } else server = new ServerSocket();
        InetSocketAddress bindAddress = bindAddress(bindHost, port);
        server.setReuseAddress(true); server.bind(bindAddress);
        DatagramSocket udp = new DatagramSocket(new InetSocketAddress(bindAddress.getAddress(), port + 1));
        ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor(task -> { Thread thread = new Thread(task, "synq-typing-expiry"); thread.setDaemon(true); return thread; });
        expiry.scheduleAtFixedRate(ChatServer::expireClassicTyping, 1, 1, TimeUnit.SECONDS);
        Thread heart = new Thread(() -> heartbeatLoop(udp), "synq-udp-heartbeat"); heart.setDaemon(true); heart.start();
        String advertised = server.getInetAddress().isAnyLocalAddress() ? InetAddress.getLocalHost().getHostAddress() : server.getInetAddress().getHostAddress();
        System.out.println("SYNQ " + (tls ? "TLS" : "TCP") + " listening on " + advertised + ":" + port + " UDP " + (port + 1));
        ThreadPoolExecutor workers = new ThreadPoolExecutor(8, 8, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(256), task -> { Thread thread = new Thread(task, "synq-client-worker"); thread.setDaemon(true); return thread; }, new ThreadPoolExecutor.AbortPolicy());
        Runnable stopServer = () -> { try { server.close(); } catch (IOException ignored) { } udp.close(); expiry.shutdownNow(); workers.shutdownNow(); };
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
                catch (RejectedExecutionException ex) { PEERS.remove(peer); peer.close(); System.err.println("Connection rejected: worker queue is full"); }
            }
        } finally {
            expiry.shutdownNow(); workers.shutdownNow(); server.close(); udp.close();
            STOP_HANDLERS.remove(port, stopServer);
            try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch (IllegalStateException ignored) { }
        }
    }

    private static InetSocketAddress bindAddress(String host, int port) throws UnknownHostException {
        return host == null || host.isBlank() || host.equals("0.0.0.0") ? new InetSocketAddress(port) : new InetSocketAddress(InetAddress.getByName(host), port);
    }

    private static void acceptPeer(Peer peer, boolean tls) {
        if (tls) try {
            SSLSocket secure = (SSLSocket) peer.socket; secure.startHandshake();
            System.out.println("TLS handshake accepted remote=" + secure.getRemoteSocketAddress() + " protocol=" + secure.getSession().getProtocol() + " cipher=" + secure.getSession().getCipherSuite());
        } catch (IOException ex) { System.err.println("TLS handshake rejected remote=" + peer.socket.getRemoteSocketAddress() + " reason=" + ex.getMessage()); peer.close(); PEERS.remove(peer); return; }
        handle(peer);
    }

    private static void heartbeatLoop(DatagramSocket socket) {
        byte[] buffer = new byte[256];
        while (!socket.isClosed()) try {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length); socket.receive(packet);
            String value = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
            String[] fields = value.split("\\t", -1); String response = null;
            if (fields.length == 3 && fields[0].equals("HEARTBEAT") && validUdpSession(fields[1], packet.getAddress())) {
                HEARTBEATS.put(fields[1], System.currentTimeMillis()); response = "HEARTBEAT_ACK\t" + fields[2];
                System.out.println("UDP HEARTBEAT id=" + fields[2] + " session=" + fields[1] + " endpoint=" + packet.getSocketAddress());
            } else if (fields.length == 3 && fields[0].equals("PING") && validUdpSession(fields[2], packet.getAddress())) {
                response = "PONG\t" + fields[1]; System.out.println("UDP PING id=" + fields[1] + " endpoint=" + packet.getSocketAddress());
            }
            if (response != null) { byte[] bytes = response.getBytes(StandardCharsets.UTF_8); socket.send(new DatagramPacket(bytes, bytes.length, packet.getAddress(), packet.getPort())); }
            long cutoff = System.currentTimeMillis() - 15000; HEARTBEATS.entrySet().removeIf(entry -> entry.getValue() < cutoff);
        } catch (IOException ex) { if (!socket.isClosed()) System.err.println("UDP: " + ex.getMessage()); }
    }

    private static boolean validUdpSession(String id, InetAddress source) {
        InetAddress sessionAddress = SESSION_ADDRESSES.get(id);
        return CONNECTED_IDS.contains(id) && sessionAddress != null && sessionAddress.equals(source);
    }

    private static void handle(Peer peer) {
        try {
            while (true) {
                String[] fields = Protocol.fields(Protocol.read(peer.in));
                switch (fields[0]) {
                    case "JOIN" -> {
                        if (peer.name != null || fields.length != 2) throw new IOException("Invalid or duplicate JOIN");
                        peer.name = Protocol.dec(fields[1]);
                        if (peer.name.isBlank() || peer.name.length() > 24) throw new IOException("Invalid username");
                        CONNECTED_IDS.add(peer.id);
                        SESSION_ADDRESSES.put(peer.id, peer.socket.getInetAddress());
                        System.out.println("Client connected id=" + peer.id + " name=" + peer.name + " remote=" + peer.socket.getRemoteSocketAddress() + " thread=" + Thread.currentThread().getName());
                        send(peer, "IDENTITY\t" + peer.id);
                        broadcast("NOTICE\t" + Protocol.enc(peer.name + " joined")); users();
                    }
                    case "CHAT" -> routeClassic(peer, fields);
                    case "TYPING_START" -> updateClassicTyping(peer, fields);
                    case "TYPING_STOP" -> stopClassicTyping(peer);
                    case "LEAVE" -> { return; }
                    default -> send(peer, "ERROR\t" + Protocol.enc("Unknown command"));
                }
            }
        } catch (Exception ex) { if (!(ex instanceof EOFException)) System.err.println("Client ended: " + ex.getMessage()); }
        finally {
            stopClassicTyping(peer); PEERS.remove(peer); CONNECTED_IDS.remove(peer.id); SESSION_ADDRESSES.remove(peer.id); HEARTBEATS.remove(peer.id); try { peer.socket.close(); } catch (IOException ignored) { }
            System.out.println("Client disconnected id=" + peer.id + " thread=" + Thread.currentThread().getName());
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
        int delivered = 0;
        for (Peer peer : PEERS) if (peer == sender || peer.name != null && (all || targets.contains(peer.id))) try { send(peer, frame); if (peer != sender) delivered++; }
        catch (IOException ex) { peer.close(); }
        send(sender, "MESSAGE_ACCEPTED\t" + messageId + "\t" + delivered);
        System.out.println("CHAT routed id=" + messageId + " sender=" + sender.id + " recipients=" + delivered + " broadcast=" + all + " thread=" + Thread.currentThread().getName());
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
    private static void users() {
        StringBuilder frame = new StringBuilder("USERS");
        for (Peer peer : PEERS) if (peer.name != null) frame.append('\t').append(peer.id).append('\t').append(Protocol.enc(peer.name));
        broadcast(frame.toString());
    }

    private static final class Peer {
        final String id = UUID.randomUUID().toString(); final Socket socket; final DataInputStream in; final OutputStream out;
        final Set<String> typingTargets = ConcurrentHashMap.newKeySet(); volatile long lastTypingAt; volatile boolean typingBroadcast; volatile String name;
        Peer(Socket socket) throws IOException { this.socket = socket; in = new DataInputStream(socket.getInputStream()); out = socket.getOutputStream(); }
        void close() { try { socket.close(); } catch (IOException ignored) { } }
    }

    private static final class NioServer {
        final String host; final int port; volatile boolean stopped; NioServer(String host, int port) { this.host = host; this.port = port; }
        void run() throws Exception {
            Selector selector = Selector.open(); ServerSocketChannel server = ServerSocketChannel.open();
            server.configureBlocking(false); server.bind(bindAddress(host, port)); server.register(selector, SelectionKey.OP_ACCEPT);
            DatagramSocket udp = new DatagramSocket(new InetSocketAddress(((InetSocketAddress) server.getLocalAddress()).getAddress(), port + 1)); Thread heart = new Thread(() -> heartbeatLoop(udp), "synq-udp-heartbeat"); heart.setDaemon(true); heart.start();
            System.out.println("SYNQ NIO listening on " + server.getLocalAddress() + " UDP " + (port + 1));
            Runnable stopServer = () -> { stopped = true; try { server.close(); } catch (IOException ignored) { } udp.close(); selector.wakeup(); };
            Thread shutdown = new Thread(stopServer, "synq-nio-shutdown"); Runtime.getRuntime().addShutdownHook(shutdown);
            STOP_HANDLERS.put(port, stopServer);
            try { while (!stopped && selector.isOpen()) {
                try { selector.select(500); if (stopped || !selector.isOpen()) break; expireNioTyping(selector);
                Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
                while (keys.hasNext()) {
                    SelectionKey key = keys.next(); keys.remove();
                    try {
                        if (key.isAcceptable()) { SocketChannel channel = server.accept(); if (channel == null) continue;
                            long clients = selector.keys().stream().filter(SelectionKey::isValid).map(SelectionKey::attachment).filter(NioPeer.class::isInstance).count();
                            if (clients >= MAX_CLIENTS) { channel.close(); System.err.println("NIO connection rejected: client limit reached"); continue; }
                            channel.configureBlocking(false); channel.setOption(StandardSocketOptions.TCP_NODELAY, true); channel.setOption(StandardSocketOptions.SO_KEEPALIVE, true); NioPeer peer = new NioPeer(channel); channel.register(selector, SelectionKey.OP_READ, peer); System.out.println("NIO accepted remote=" + channel.getRemoteAddress() + " thread=" + Thread.currentThread().getName()); }
                        else { if (key.isReadable()) read(key, selector); if (key.isValid() && key.isWritable()) write(key); }
                    } catch (Exception ex) { if (key.attachment() instanceof NioPeer peer) drop(peer, selector); }
                }
                } catch (ClosedSelectorException ex) { break; }
            } } finally { if (selector.isOpen()) for (SelectionKey key : new ArrayList<>(selector.keys())) if (key.attachment() instanceof NioPeer peer) drop(peer, selector); server.close(); udp.close(); selector.close(); STOP_HANDLERS.remove(port, stopServer); try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch (IllegalStateException ignored) { } }
        }
        void read(SelectionKey key, Selector selector) throws Exception {
            NioPeer peer = (NioPeer) key.attachment(); int count = peer.channel.read(peer.input); if (count < 0) { drop(peer, selector); return; }
            peer.input.flip();
            while (peer.input.remaining() >= 4) {
                peer.input.mark(); int length = peer.input.getInt();
                if (length < 1 || length > Protocol.MAX_FRAME) { drop(peer, selector); return; }
                if (peer.input.remaining() < length) { peer.input.reset(); break; }
                byte[] bytes = new byte[length]; peer.input.get(bytes); process(peer, Protocol.decodeUtf8(bytes), selector);
            }
            peer.input.compact();
        }
        void write(SelectionKey key) throws IOException {
            NioPeer peer = (NioPeer) key.attachment();
            while (!peer.output.isEmpty()) { ByteBuffer buffer = peer.output.peek(); peer.channel.write(buffer); if (buffer.hasRemaining()) return; peer.output.poll(); }
            key.interestOps(key.interestOps() & ~SelectionKey.OP_WRITE);
        }
        void process(NioPeer peer, String frame, Selector selector) throws Exception {
            String[] fields = Protocol.fields(frame);
            if (fields[0].equals("JOIN")) {
                if (peer.name != null || fields.length != 2) { drop(peer, selector); return; }
                peer.name = Protocol.dec(fields[1]); if (peer.name.isBlank() || peer.name.length() > 24) { drop(peer, selector); return; }
                CONNECTED_IDS.add(peer.id); SESSION_ADDRESSES.put(peer.id, ((InetSocketAddress) peer.channel.getRemoteAddress()).getAddress()); System.out.println("NIO client joined id=" + peer.id + " name=" + peer.name + " thread=" + Thread.currentThread().getName());
                nioSend(peer, "IDENTITY\t" + peer.id, selector); nioBroadcast("NOTICE\t" + Protocol.enc(peer.name + " joined"), selector); nioUsers(selector);
            } else if (fields[0].equals("CHAT") && peer.name != null) routeNio(peer, fields, selector);
            else if (fields[0].equals("TYPING_START") && peer.name != null) updateNioTyping(peer, fields, selector);
            else if (fields[0].equals("TYPING_STOP")) stopNioTyping(peer, selector);
            else if (fields[0].equals("LEAVE")) drop(peer, selector);
        }
        void routeNio(NioPeer sender, String[] fields, Selector selector) throws Exception {
            stopNioTyping(sender, selector);
            if (fields.length < 3) { nioSend(sender, "ERROR\t" + Protocol.enc("Choose at least one recipient"), selector); return; }
            String message = Protocol.dec(fields[1]); if (message.getBytes(StandardCharsets.UTF_8).length > 60000) { nioSend(sender, "ERROR\t" + Protocol.enc("Message exceeds the supported size"), selector); return; }
            boolean all = fields[2].equals("*"); Set<String> targets = new LinkedHashSet<>();
            if (all && fields.length != 3) { nioSend(sender, "ERROR\t" + Protocol.enc("Broadcast cannot include additional recipients"), selector); return; }
            if (!all) for (int i = 2; i < fields.length; i++) {
                String id = fields[i]; if (id.isBlank() || nioFind(id, selector).isEmpty()) { nioSend(sender, "ERROR\t" + Protocol.enc("Recipient is not connected"), selector); return; } targets.add(id);
            }
            String messageId = UUID.randomUUID().toString();
            StringBuilder event = new StringBuilder("CHAT\t").append(messageId).append('\t').append(sender.id).append('\t')
                    .append(Protocol.enc(sender.name)).append('\t').append(System.currentTimeMillis()).append('\t').append(Protocol.enc(message));
            if (all) event.append("\t*"); else for (String id : targets) event.append('\t').append(id);
            int delivered = 0;
            for (SelectionKey key : selector.keys()) if (key.isValid() && key.attachment() instanceof NioPeer peer && peer.name != null && (peer == sender || all || targets.contains(peer.id))) { nioSend(peer, event.toString(), selector); if (peer != sender) delivered++; }
            nioSend(sender, "MESSAGE_ACCEPTED\t" + messageId + "\t" + delivered, selector);
            System.out.println("NIO CHAT routed id=" + messageId + " sender=" + sender.id + " recipients=" + delivered + " broadcast=" + all);
        }
        void updateNioTyping(NioPeer sender, String[] fields, Selector selector) throws Exception {
            Set<String> next = new HashSet<>();
            if (fields.length > 1 && fields[1].equals("*")) {
                for (SelectionKey key : selector.keys()) if (key.isValid() && key.attachment() instanceof NioPeer peer && peer != sender && peer.name != null) next.add(peer.id);
            } else {
                for (int i = 1; i < fields.length; i++) { String targetId = fields[i]; for (SelectionKey key : selector.keys()) if (key.isValid() && key.attachment() instanceof NioPeer peer && peer.id.equals(targetId) && peer != sender && peer.name != null) next.add(peer.id); }
            }
            Set<String> previous = new HashSet<>(sender.typingTargets);
            boolean all = fields.length > 1 && fields[1].equals("*"); boolean scopeChanged = sender.typingBroadcast != all; boolean targetsChanged = !previous.equals(next) || scopeChanged;
            for (String id : previous) if (!next.contains(id) || scopeChanged) nioFind(id, selector).ifPresent(peer -> nioSafeSend(peer, "TYPING_STOP\t" + sender.id, selector));
            for (String id : next) if (!previous.contains(id) || targetsChanged) nioFind(id, selector).ifPresent(peer -> nioSafeSend(peer, nioTypingStartFrame(sender, all, next), selector));
            sender.typingTargets.clear(); sender.typingTargets.addAll(next); sender.typingBroadcast = all; sender.lastTypingAt = System.currentTimeMillis();
        }
        String nioTypingStartFrame(NioPeer sender, boolean all, Set<String> targets) {
            StringBuilder frame = new StringBuilder("TYPING_START\t").append(sender.id).append('\t').append(Protocol.enc(sender.name));
            if (all) frame.append("\t*"); else for (String id : targets) frame.append('\t').append(id);
            return frame.toString();
        }
        void stopNioTyping(NioPeer sender, Selector selector) {
            Set<String> previous = new HashSet<>(sender.typingTargets); sender.typingTargets.clear(); sender.typingBroadcast = false; sender.lastTypingAt = 0;
            for (String id : previous) nioFind(id, selector).ifPresent(peer -> nioSafeSend(peer, "TYPING_STOP\t" + sender.id, selector));
        }
        void expireNioTyping(Selector selector) {
            long now = System.currentTimeMillis();
            for (SelectionKey key : selector.keys()) if (key.attachment() instanceof NioPeer peer && !peer.typingTargets.isEmpty() && now - peer.lastTypingAt > 5000) stopNioTyping(peer, selector);
        }
        Optional<NioPeer> nioFind(String id, Selector selector) {
            return selector.keys().stream().filter(SelectionKey::isValid).map(SelectionKey::attachment).filter(NioPeer.class::isInstance).map(NioPeer.class::cast).filter(peer -> peer.id.equals(id) && peer.name != null).findFirst();
        }
        void nioSafeSend(NioPeer peer, String frame, Selector selector) { try { nioSend(peer, frame, selector); } catch (Exception ex) { drop(peer, selector); } }
        void nioUsers(Selector selector) throws Exception {
            StringBuilder frame = new StringBuilder("USERS");
            for (SelectionKey key : selector.keys()) if (key.isValid() && key.attachment() instanceof NioPeer peer && peer.name != null) frame.append('\t').append(peer.id).append('\t').append(Protocol.enc(peer.name));
            nioBroadcast(frame.toString(), selector);
        }
        void nioSend(NioPeer peer, String frame, Selector selector) throws Exception {
            SelectionKey key = peer.channel.keyFor(selector); if (key == null || !key.isValid()) return;
            peer.output.add(ByteBuffer.wrap(Protocol.frame(frame))); key.interestOps(key.interestOps() | SelectionKey.OP_WRITE); selector.wakeup();
        }
        void nioBroadcast(String frame, Selector selector) throws Exception {
            for (SelectionKey key : selector.keys()) if (key.isValid() && key.attachment() instanceof NioPeer peer && peer.name != null) nioSend(peer, frame, selector);
        }
        void drop(NioPeer peer, Selector selector) {
            if (peer.closed) return; peer.closed = true;
            stopNioTyping(peer, selector); try { peer.channel.close(); } catch (IOException ignored) { }
            CONNECTED_IDS.remove(peer.id); SESSION_ADDRESSES.remove(peer.id); HEARTBEATS.remove(peer.id); System.out.println("NIO client disconnected id=" + peer.id + " thread=" + Thread.currentThread().getName());
            if (peer.name != null) try { nioBroadcast("NOTICE\t" + Protocol.enc(peer.name + " left"), selector); nioUsers(selector); } catch (Exception ignored) { }
        }
    }

    private static final class NioPeer {
        final String id = UUID.randomUUID().toString(); final SocketChannel channel;
        final ByteBuffer input = ByteBuffer.allocate(Protocol.MAX_FRAME + 4); final Queue<ByteBuffer> output = new ConcurrentLinkedQueue<>();
        final Set<String> typingTargets = new HashSet<>(); long lastTypingAt; boolean typingBroadcast, closed; String name;
        NioPeer(SocketChannel channel) { this.channel = channel; }
        void close() { closed = true; try { channel.close(); } catch (IOException ignored) { } }
    }
}
