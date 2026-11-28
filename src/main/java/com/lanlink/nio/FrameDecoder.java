package com.lanlink.nio;

import com.lanlink.protocol.Protocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns bytes collected by non-blocking reads into complete length-prefixed frames.
 * A non-blocking read can return half a frame or several frames at once; the bytes of
 * an incomplete frame stay in the buffer until the next read completes it.
 */
public final class FrameDecoder {
    private FrameDecoder() { }

    /**
     * @param input a buffer in write mode, exactly as {@code channel.read(input)} left it
     * @return every complete frame; the buffer is returned to write mode holding only the partial tail
     * @throws IOException if a length prefix is outside 1..64 KiB or a frame is not valid UTF-8
     */
    public static List<String> drain(ByteBuffer input) throws IOException {
        List<String> frames = new ArrayList<>();
        input.flip(); // switch to read mode
        try {
            while (input.remaining() >= 4) {
                input.mark();
                int length = input.getInt(); // 4-byte big-endian length prefix
                if (length < 1 || length > Protocol.MAX_FRAME) throw new IOException("Invalid frame length " + length);
                if (input.remaining() < length) {
                    input.reset(); // partial frame: keep the prefix for the next read
                    break;
                }
                byte[] bytes = new byte[length];
                input.get(bytes);
                frames.add(Protocol.decodeUtf8(bytes));
            }
        } finally {
            input.compact(); // move the unread tail to the front and return to write mode
        }
        return frames;
    }
}
