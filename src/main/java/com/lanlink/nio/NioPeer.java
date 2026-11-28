package com.lanlink.nio;

import com.lanlink.protocol.Protocol;
import com.lanlink.security.Role;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

/** State of one non-blocking client connection. Only the selector thread reads or changes it. */
final class NioPeer {
    final String id = UUID.randomUUID().toString();
    final SocketChannel channel;
    final InetAddress address;

    /** Bytes read but not yet forming a complete frame: room for one maximum frame plus its 4-byte prefix. */
    final ByteBuffer input = ByteBuffer.allocate(Protocol.MAX_FRAME + 4);

    /** Frames waiting to be written. After a partial write the unfinished buffer stays at the head. */
    final Queue<Outgoing> output = new ArrayDeque<>();

    /** One queued frame; {@code delivery} is set for recipient copies of a chat message (M1 receipts). */
    record Outgoing(ByteBuffer buffer, Delivery delivery) { }

    final Set<String> typingTargets = new HashSet<>();
    long lastTypingAt;
    boolean typingBroadcast;
    boolean closed;
    /** Set when an error frame must reach the client before the server closes the connection. */
    boolean closeAfterFlush;
    String name;
    /** Authenticated account behind the session token (M5). */
    String username;
    Role role = Role.USER;
    /** M2: no UDP heartbeat for 10 s. */
    boolean away;

    NioPeer(SocketChannel channel, InetAddress address) {
        this.channel = channel;
        this.address = address;
    }
}
