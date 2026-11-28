package com.lanlink.tcp;

import com.lanlink.protocol.Protocol;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** M1: a read timeout in the middle of a frame must not lose bytes or break the framing. */
class FrameReaderTest {
    /** Returns one byte per call and throws SocketTimeoutException on every other call, like a slow link with setSoTimeout. */
    private static final class SlowStream extends InputStream {
        private final byte[] data;
        private int position, calls;
        SlowStream(byte[] data) { this.data = data; }
        @Override public int read() { throw new UnsupportedOperationException(); }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (++calls % 2 == 0) throw new SocketTimeoutException("Read timed out");
            if (position >= data.length) return -1;
            buffer[offset] = data[position++];
            return 1;
        }
    }

    @Test void timeoutsBetweenAndInsideFramesKeepPartialProgress() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(Protocol.frame("DELIVERED\tm1\t2"));
        wire.write(Protocol.frame("READ\tm1\treader"));
        FrameReader reader = new FrameReader(new SlowStream(wire.toByteArray()));
        List<String> frames = new ArrayList<>();
        int timeouts = 0;
        while (frames.size() < 2) {
            try { frames.add(reader.read()); } catch (SocketTimeoutException expected) { timeouts++; }
        }
        assertEquals(List.of("DELIVERED\tm1\t2", "READ\tm1\treader"), frames);
        assertTrue(timeouts > 10, "the reader resumed after " + timeouts + " timeouts");
    }

    @Test void connectionClosedMidFrameIsAnEof() throws Exception {
        byte[] frame = Protocol.frame("CHAT\tpartial");
        FrameReader reader = new FrameReader(new java.io.ByteArrayInputStream(Arrays.copyOf(frame, frame.length - 3)));
        assertThrows(EOFException.class, reader::read);
    }
}
