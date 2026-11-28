package com.lanlink.support;

import com.lanlink.protocol.Protocol;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.DatagramSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** Minimal blocking chat client for integration tests (frames as String[] fields). */
public final class TestChatClient implements Closeable {
    private final Socket socket = new Socket();
    private final DataInputStream input;
    private final OutputStream output;
    private final Queue<String[]> pending = new ArrayDeque<>();

    public TestChatClient(int port) throws IOException {
        socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1000);
        socket.setSoTimeout(120);
        input = new DataInputStream(socket.getInputStream());
        output = socket.getOutputStream();
    }

    public static TestChatClient connectWhenReady(int port) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        IOException last = null;
        while (System.nanoTime() < deadline) {
            try { return new TestChatClient(port); } catch (IOException ex) { last = ex; Thread.sleep(80); }
        }
        throw new AssertionError("server on " + port + " did not start; last error=" + last, last);
    }

    /** Joins (with an optional session token) and returns the server-issued session id. */
    public String join(String name, String token) throws Exception {
        send("JOIN\t" + Protocol.enc(name) + (token == null ? "" : "\t" + token));
        return await("IDENTITY", Duration.ofSeconds(4))[1];
    }

    public void send(String frame) throws IOException {
        output.write(Protocol.frame(frame));
        output.flush();
    }

    public void sendFragmented(String frame, int chunkSize) throws Exception {
        byte[] bytes = Protocol.frame(frame);
        for (int i = 0; i < bytes.length; i += chunkSize) {
            output.write(bytes, i, Math.min(chunkSize, bytes.length - i));
            output.flush();
            Thread.sleep(2);
        }
    }

    public String[] await(String command, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            for (Iterator<String[]> it = pending.iterator(); it.hasNext();) {
                String[] fields = it.next();
                if (fields[0].equals(command)) { it.remove(); return fields; }
            }
            try {
                String[] fields = Protocol.fields(Protocol.read(input));
                if (fields[0].equals(command)) return fields;
                pending.add(fields);
            } catch (SocketTimeoutException ignored) { }
        }
        throw new AssertionError("Timed out waiting for " + command);
    }

    public void assertNo(String command, Duration duration) throws Exception {
        long deadline = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() < deadline) {
            for (String[] fields : pending) assertNotEquals(command, fields[0], "unexpected " + command);
            try {
                String[] fields = Protocol.fields(Protocol.read(input));
                assertNotEquals(command, fields[0], "unexpected " + command);
                pending.add(fields);
            } catch (SocketTimeoutException ignored) { }
        }
    }

    /** True if the server closes the connection within the timeout (frames before EOF are kept). */
    public boolean closedByServer(Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            try { pending.add(Protocol.fields(Protocol.read(input))); }
            catch (SocketTimeoutException ignored) { }
            catch (EOFException | java.net.SocketException closed) { return true; }
        }
        return false;
    }

    @Override public void close() throws IOException {
        socket.close();
    }

    /** A TCP port whose UDP port + 1 is also free (chat + heartbeat). */
    public static int freeTcpUdpPair() throws IOException {
        for (int attempt = 0; attempt < 100; attempt++) {
            try (ServerSocket tcp = new ServerSocket(0)) {
                int port = tcp.getLocalPort();
                if (port >= 65530) continue;
                try (DatagramSocket udp = new DatagramSocket(port + 1)) { return port; } catch (IOException ignored) { }
            }
        }
        throw new IOException("no free TCP/UDP port pair");
    }
}
