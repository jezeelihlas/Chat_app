package com.lanlink.server;

import java.net.InetAddress;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Live chat sessions shared by every chat transport (classic TCP, TLS, NIO) and by the
 * UDP, file and auth services that run beside them.
 */
public final class Sessions {
    /**
     * @param outbound thread-safe way to push one text frame to this session's chat connection
     */
    public record Session(String id, String displayName, String username, InetAddress address, Consumer<String> outbound) { }

    private static final Map<String, Session> LIVE = new ConcurrentHashMap<>();

    private Sessions() { }

    public static void register(Session session) {
        LIVE.put(session.id(), session);
    }

    public static void unregister(String sessionId) {
        LIVE.remove(sessionId);
    }

    public static Optional<Session> find(String sessionId) {
        return Optional.ofNullable(sessionId == null ? null : LIVE.get(sessionId));
    }

    public static boolean isLive(String sessionId) {
        return sessionId != null && LIVE.containsKey(sessionId);
    }

    /** UDP probes are only accepted from the IP address that owns the live TCP session. */
    public static boolean validUdpSource(String sessionId, InetAddress source) {
        Session session = sessionId == null ? null : LIVE.get(sessionId);
        return session != null && session.address() != null && session.address().equals(source);
    }

    /** Sends a frame to a live session's chat connection; false if the session is gone. */
    public static boolean send(String sessionId, String frame) {
        Session session = LIVE.get(sessionId);
        if (session == null) return false;
        session.outbound().accept(frame);
        return true;
    }

    public static int count() {
        return LIVE.size();
    }
}
