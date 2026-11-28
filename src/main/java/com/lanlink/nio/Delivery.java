package com.lanlink.nio;

/**
 * Tracks the recipient copies of one chat message on the selector thread.
 * When every copy is either fully written to its socket or abandoned (recipient dropped),
 * the server sends DELIVERED to the sender with the number actually written.
 */
final class Delivery {
    final String messageId;
    final NioPeer sender;
    int pending;
    int written;

    Delivery(String messageId, NioPeer sender, int pending) {
        this.messageId = messageId;
        this.sender = sender;
        this.pending = pending;
    }
}
