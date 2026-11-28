package com.lanlink.tcp;

import com.lanlink.protocol.Protocol;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;

/**
 * Reads length-prefixed frames from a socket that has a read timeout (Socket.setSoTimeout).
 *
 * DataInputStream.readInt()/readFully() lose the bytes they already consumed if a
 * SocketTimeoutException interrupts them in the middle of a frame. This reader keeps its
 * progress in fields, so after a timeout the caller can simply call read() again and the
 * framing stays intact.
 */
public final class FrameReader {
    private final InputStream in;
    private final byte[] header = new byte[4];
    private int headerFilled;
    private byte[] body;
    private int bodyFilled;

    public FrameReader(InputStream in) {
        this.in = in;
    }

    /**
     * @return the next complete frame
     * @throws SocketTimeoutException if the socket timeout expired first; partial progress is kept
     * @throws EOFException if the server closed the connection
     */
    public String read() throws IOException {
        while (headerFilled < 4) {
            int n = in.read(header, headerFilled, 4 - headerFilled); // may throw SocketTimeoutException
            if (n < 0) throw new EOFException("The server closed the connection");
            headerFilled += n;
        }
        if (body == null) {
            int length = ByteBuffer.wrap(header).getInt(); // big-endian length prefix
            if (length < 1 || length > Protocol.MAX_FRAME) throw new IOException("Invalid frame length " + length);
            body = new byte[length];
            bodyFilled = 0;
        }
        while (bodyFilled < body.length) {
            int n = in.read(body, bodyFilled, body.length - bodyFilled);
            if (n < 0) throw new EOFException("The server closed the connection");
            bodyFilled += n;
        }
        byte[] complete = body;
        body = null;
        headerFilled = 0;
        return Protocol.decodeUtf8(complete);
    }
}
