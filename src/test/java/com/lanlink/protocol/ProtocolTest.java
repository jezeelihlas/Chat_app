package com.lanlink.protocol;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.ByteBuffer;
import static org.junit.jupiter.api.Assertions.*;

class ProtocolTest {
    @Test void utf8FramesRoundTripAndBase64FieldsPreserveUnicode() throws Exception {
        String text = "SYNQ 你好 — hello";
        byte[] frame = Protocol.frame(text);
        assertEquals(text, Protocol.read(new DataInputStream(new ByteArrayInputStream(frame))));
        assertEquals(text, Protocol.dec(Protocol.enc(text)));
    }

    @Test void rejectsOversizedAndIncompleteFrames() throws Exception {
        assertThrows(IOException.class, () -> Protocol.frame("x".repeat(Protocol.MAX_FRAME + 1)));
        byte[] incomplete = ByteBuffer.allocate(7).putInt(4).put(new byte[]{1, 2, 3}).array();
        assertThrows(EOFException.class, () -> Protocol.read(new DataInputStream(new ByteArrayInputStream(incomplete))));
    }

    @Test void rejectsMalformedUtf8InsteadOfSilentlyReplacingBytes() throws Exception {
        byte[] invalid = ByteBuffer.allocate(5).putInt(1).put((byte) 0xC3).array();
        assertThrows(IOException.class, () -> Protocol.read(new DataInputStream(new ByteArrayInputStream(invalid))));
    }

    @Test void readsPartialStreamChunksAndMultipleFramesFromOneStream() throws Exception {
        ByteArrayOutputStream joined = new ByteArrayOutputStream(); joined.write(Protocol.frame("first")); joined.write(Protocol.frame("second"));
        InputStream fragmented = new FilterInputStream(new ByteArrayInputStream(joined.toByteArray())) {
            @Override public int read(byte[] bytes, int offset, int length) throws IOException { return super.read(bytes, offset, Math.min(2, length)); }
        };
        DataInputStream input = new DataInputStream(fragmented);
        assertEquals("first", Protocol.read(input)); assertEquals("second", Protocol.read(input));
    }
}
