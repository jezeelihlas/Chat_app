package com.lanlink.nio;

import com.lanlink.protocol.Protocol;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrameDecoderTest {
    @Test void reassemblesFramesDeliveredOneByteAtATime() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(Protocol.frame("JOIN\t" + Protocol.enc("Alice")));
        wire.write(Protocol.frame("CHAT\t" + Protocol.enc("héllo 你好") + "\t*"));
        byte[] bytes = wire.toByteArray();

        ByteBuffer input = ByteBuffer.allocate(Protocol.MAX_FRAME + 4);
        List<String> frames = new ArrayList<>();
        for (byte b : bytes) { // simulate the worst case: every non-blocking read returns a single byte
            input.put(b);
            frames.addAll(FrameDecoder.drain(input));
        }
        assertEquals(List.of("JOIN\t" + Protocol.enc("Alice"), "CHAT\t" + Protocol.enc("héllo 你好") + "\t*"), frames);
        assertEquals(0, input.position(), "no bytes left over once both frames are complete");
    }

    @Test void returnsSeveralFramesFromOneReadAndKeepsThePartialTail() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(Protocol.frame("one"));
        wire.write(Protocol.frame("two"));
        byte[] third = Protocol.frame("three");
        wire.write(third, 0, 5); // prefix + first byte of the third frame
        ByteBuffer input = ByteBuffer.allocate(64).put(wire.toByteArray());

        assertEquals(List.of("one", "two"), FrameDecoder.drain(input));
        assertEquals(5, input.position(), "partial third frame stays buffered");
        input.put(third, 5, third.length - 5);
        assertEquals(List.of("three"), FrameDecoder.drain(input));
    }

    @Test void rejectsAnInvalidLengthPrefix() {
        ByteBuffer input = ByteBuffer.allocate(16).putInt(Protocol.MAX_FRAME + 1);
        assertThrows(IOException.class, () -> FrameDecoder.drain(input));
    }
}
