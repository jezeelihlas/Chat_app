package com.lanlink.server;

import com.lanlink.protocol.Protocol;
import com.lanlink.security.Role;
import com.lanlink.security.TokenStore;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.nio.file.*;
import javax.net.ssl.*;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ChatServerIntegrationTest {
    @Test void classicTcpRoutesTypingAndPrivateGroupAndBroadcastMessages() throws Exception { runScenario("classic"); }
    @Test void nioRoutesTypingAndPrivateGroupAndBroadcastMessages() throws Exception { runScenario("nio"); }
    @Test void classicSupportsFiveConcurrentClientsAndConcurrentMessages() throws Exception { fiveClientScenario("classic"); }
    @Test void nioSupportsFiveConcurrentClientsAndConcurrentMessages() throws Exception { fiveClientScenario("nio"); }
    @Test void udpPingPongReportsRttAndUdpLossDoesNotCloseTcp() throws Exception { udpScenario("classic"); }
    @Test void nioUdpPingPongReportsRttAndUdpLossDoesNotCloseTcp() throws Exception { udpScenario("nio"); }
    @Test void tlsAcceptsTrustedClientRejectsUntrustedAndPlaintextAndDeliversChat() throws Exception { tlsScenario(); }

    private void runScenario(String mode) throws Exception {
        int port = availableTcpAndUdpPair();
        Thread server = new Thread(() -> { try { ChatServer.start(mode, "127.0.0.1", port); } catch (Exception ex) { ex.printStackTrace(); } }, "test-synq-" + mode);
        server.setDaemon(true); server.start();
        TestClient alice = connectWhenReady(port), sara = null, nimal = null;
        try {
            alice.join("Alice"); String aliceId = alice.await("IDENTITY", Duration.ofSeconds(3))[1];
            sara = new TestClient(port); sara.join("Sara"); String saraId = sara.await("IDENTITY", Duration.ofSeconds(3))[1];
            nimal = new TestClient(port); nimal.join("Nimal"); String nimalId = nimal.await("IDENTITY", Duration.ofSeconds(3))[1];

            alice.send("TYPING_START\t" + saraId);
            assertEquals(aliceId, sara.await("TYPING_START", Duration.ofSeconds(3))[1]);
            sara.assertNo("TYPING_START", Duration.ofMillis(350));
            sara.send("TYPING_START\t" + aliceId);
            assertEquals(saraId, alice.await("TYPING_START", Duration.ofSeconds(3))[1]);
            sara.send("TYPING_STOP"); alice.await("TYPING_STOP", Duration.ofSeconds(3));

            alice.send("TYPING_START\t" + saraId + "\t" + nimalId);
            assertEquals(aliceId, nimal.await("TYPING_START", Duration.ofSeconds(3))[1]);
            alice.send("TYPING_START\t" + nimalId);
            sara.await("TYPING_STOP", Duration.ofSeconds(3));
            alice.send("TYPING_STOP"); nimal.await("TYPING_STOP", Duration.ofSeconds(3));

            alice.send("TYPING_START\t" + saraId); sara.await("TYPING_START", Duration.ofSeconds(3));
            alice.sendFragmented("CHAT\t" + Protocol.enc("private") + "\t" + saraId, 2);
            sara.await("TYPING_STOP", Duration.ofSeconds(3));
            assertEquals("private", Protocol.dec(alice.await("CHAT", Duration.ofSeconds(3))[5]));
            assertEquals("private", Protocol.dec(sara.await("CHAT", Duration.ofSeconds(3))[5]));
            assertEquals("1", alice.await("MESSAGE_ACCEPTED", Duration.ofSeconds(3))[2]);
            nimal.assertNo("CHAT", Duration.ofMillis(350));

            alice.send("CHAT\t" + Protocol.enc("selected group") + "\t" + saraId + "\t" + nimalId);
            assertEquals("selected group", Protocol.dec(sara.await("CHAT", Duration.ofSeconds(3))[5]));
            assertEquals("selected group", Protocol.dec(nimal.await("CHAT", Duration.ofSeconds(3))[5]));

            alice.send("CHAT\t" + Protocol.enc("broadcast") + "\t*");
            assertEquals("broadcast", Protocol.dec(sara.await("CHAT", Duration.ofSeconds(3))[5]));
            assertEquals("broadcast", Protocol.dec(nimal.await("CHAT", Duration.ofSeconds(3))[5]));
            alice.send("TYPING_START\t*");
            sara.await("TYPING_START", Duration.ofSeconds(3)); nimal.await("TYPING_START", Duration.ofSeconds(3));
            alice.send("TYPING_STOP"); sara.await("TYPING_STOP", Duration.ofSeconds(3)); nimal.await("TYPING_STOP", Duration.ofSeconds(3));
            alice.send("TYPING_START\t" + saraId); sara.await("TYPING_START", Duration.ofSeconds(3));
            alice.send("CHAT\t" + Protocol.enc("invalid target") + "\t" + UUID.randomUUID());
            assertEquals("Recipient is not connected", Protocol.dec(alice.await("ERROR", Duration.ofSeconds(3))[1]));
            nimal.assertNo("CHAT", Duration.ofMillis(250));
            sara.await("TYPING_STOP", Duration.ofSeconds(7)); // Server expiry handles a lost client stop event.
            alice.send("TYPING_START\t" + saraId); sara.await("TYPING_START", Duration.ofSeconds(3));
            alice.close(); sara.await("TYPING_STOP", Duration.ofSeconds(3));
        } finally {
            alice.close(); if (sara != null) sara.close(); if (nimal != null) nimal.close();
            ChatServer.stop(port); server.join(2000);
        }
    }

    private void fiveClientScenario(String mode) throws Exception {
        int port = availableTcpAndUdpPair();
        Thread server = new Thread(() -> { try { ChatServer.start(mode, "127.0.0.1", port); } catch (Exception ex) { if (!Thread.currentThread().isInterrupted()) throw new RuntimeException(ex); } }, "test-five-" + mode);
        server.setDaemon(true); server.start();
        ExecutorService connectors = Executors.newFixedThreadPool(5);
        List<TestClient> clients = new ArrayList<>();
        try {
            List<Future<TestClient>> futures = new ArrayList<>();
            for (int i = 0; i < 5; i++) { final int number = i; futures.add(connectors.submit(() -> { TestClient c = connectWhenReady(port); c.join("User" + (char)('A' + number)); c.await("IDENTITY", Duration.ofSeconds(5)); return c; })); }
            for (Future<TestClient> future : futures) clients.add(future.get(8, TimeUnit.SECONDS));
            ExecutorService senders = Executors.newFixedThreadPool(5);
            try {
                List<Future<?>> writes = new ArrayList<>();
                for (int i = 0; i < clients.size(); i++) { final int number = i; writes.add(senders.submit(() -> { clients.get(number).send("CHAT\t" + Protocol.enc("parallel-" + number) + "\t*" ); return null; })); }
                for (Future<?> write : writes) write.get(5, TimeUnit.SECONDS);
            } finally { senders.shutdownNow(); }
            for (TestClient client : clients) {
                Set<String> payloads = new HashSet<>();
                for (int i = 0; i < 5; i++) { String[] chat = client.await("CHAT", Duration.ofSeconds(6)); payloads.add(Protocol.dec(chat[5])); }
                assertEquals(Set.of("parallel-0", "parallel-1", "parallel-2", "parallel-3", "parallel-4"), payloads, mode + " delivered complete, uncorrupted frames to all five clients");
            }
        } finally {
            for (TestClient client : clients) client.close(); connectors.shutdownNow(); ChatServer.stop(port); server.join(2000);
        }
    }

    private void udpScenario(String mode) throws Exception {
        int port = availableTcpAndUdpPair();
        Thread server = new Thread(() -> { try { ChatServer.start(mode, "127.0.0.1", port); } catch (Exception ex) { if (!Thread.currentThread().isInterrupted()) throw new RuntimeException(ex); } }, "test-udp-" + mode);
        server.setDaemon(true); server.start(); TestClient alice = connectWhenReady(port), bob = null;
        try {
            alice.join("Alice"); String aliceId = alice.await("IDENTITY", Duration.ofSeconds(4))[1];
            bob = new TestClient(port); bob.join("Bob"); String bobId = bob.await("IDENTITY", Duration.ofSeconds(4))[1];
            try (DatagramSocket udp = new DatagramSocket()) {
                udp.setSoTimeout(1200); InetAddress loopback = InetAddress.getLoopbackAddress(); String packetId = "hb-" + UUID.randomUUID();
                sendUdp(udp, "HEARTBEAT\t" + aliceId + "\t" + packetId, loopback, port + 1);
                assertEquals("HEARTBEAT_ACK\t" + packetId, receiveUdp(udp));
                String pingId = "ping-" + UUID.randomUUID(); long sentAt = System.nanoTime();
                sendUdp(udp, "PING\t" + pingId + "\t" + aliceId, loopback, port + 1);
                assertEquals("PONG\t" + pingId, receiveUdp(udp));
                long rttMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sentAt); assertTrue(rttMillis >= 0 && rttMillis < 1200, "RTT measured on sending client: " + rttMillis + "ms");

                int closedPort; try (DatagramSocket blackhole = new DatagramSocket(0)) { closedPort = blackhole.getLocalPort(); }
                udp.setSoTimeout(250); sendUdp(udp, "PING\tlost-packet\t" + aliceId, loopback, closedPort);
                assertThrows(SocketTimeoutException.class, () -> receiveUdp(udp));
            }
            alice.send("CHAT\t" + Protocol.enc("TCP remains healthy after UDP timeout") + "\t" + bobId);
            assertEquals("TCP remains healthy after UDP timeout", Protocol.dec(bob.await("CHAT", Duration.ofSeconds(3))[5]));
        } finally { alice.close(); if (bob != null) bob.close(); ChatServer.stop(port); server.join(2000); }
    }

    private void tlsScenario() throws Exception {
        int port = availableTcpAndUdpPair(); Path dir = Files.createTempDirectory("synq-tls-test");
        Path keyStore = dir.resolve("server.p12"), trustStore = dir.resolve("client-trust.p12"), cert = dir.resolve("server.crt");
        String password = "test-only-password";
        runKeytool("-genkeypair", "-alias", "synq-test", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-storetype", "PKCS12", "-keystore", keyStore.toString(), "-storepass", password, "-keypass", password, "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-noprompt");
        runKeytool("-exportcert", "-alias", "synq-test", "-keystore", keyStore.toString(), "-storepass", password, "-rfc", "-file", cert.toString());
        runKeytool("-importcert", "-alias", "synq-test", "-file", cert.toString(), "-storetype", "PKCS12", "-keystore", trustStore.toString(), "-storepass", password, "-noprompt");
        String oldStore = System.getProperty("lanlink.keystore"), oldPassword = System.getProperty("lanlink.storepass");
        System.setProperty("lanlink.keystore", keyStore.toString()); System.setProperty("lanlink.storepass", password);
        AtomicReference<Throwable> startupFailure = new AtomicReference<>();
        Thread server = new Thread(() -> { try { ChatServer.start("tls", "127.0.0.1", port); } catch (Throwable ex) { startupFailure.set(ex); } }, "test-synq-tls"); server.setDaemon(true); server.start();
        SSLSocket alice = null, bob = null;
        try {
            waitForListener(port, startupFailure);
            SSLContext trusted = clientContext(trustStore, password);
            alice = tlsConnect(trusted, port); alice.setSoTimeout(1200); String aliceId = tlsJoin(alice, "Alice");
            assertTrue(alice.getSession().getProtocol().equals("TLSv1.3") || alice.getSession().getProtocol().equals("TLSv1.2"));
            bob = tlsConnect(trusted, port); bob.setSoTimeout(1200); String bobId = tlsJoin(bob, "Bob");
            writeTls(alice, "CHAT\t" + Protocol.enc("trusted TLS private") + "\t" + bobId);
            assertEquals("trusted TLS private", Protocol.dec(readUntil(alice, "CHAT")[5]));
            assertEquals("trusted TLS private", Protocol.dec(readUntil(bob, "CHAT")[5]));
            assertEquals("1", readUntil(alice, "MESSAGE_ACCEPTED")[2]);

            SSLSocket untrusted = (SSLSocket) SSLContext.getDefault().getSocketFactory().createSocket("127.0.0.1", port);
            untrusted.setSoTimeout(2000); SSLParameters params = untrusted.getSSLParameters(); params.setEndpointIdentificationAlgorithm("HTTPS"); untrusted.setSSLParameters(params);
            assertThrows(IOException.class, untrusted::startHandshake, "default trust must reject the self-signed development certificate"); untrusted.close();

            try (Socket plaintext = new Socket("127.0.0.1", port)) {
                plaintext.setSoTimeout(1500); plaintext.getOutputStream().write(Protocol.frame("JOIN\t" + Protocol.enc("Plaintext"))); plaintext.getOutputStream().flush();
                assertThrows(IOException.class, () -> Protocol.read(new DataInputStream(plaintext.getInputStream())), "plain TCP must not complete TLS application framing");
            }
            System.out.println("TLS TEST negotiated=" + alice.getSession().getProtocol() + " cipher=" + alice.getSession().getCipherSuite() + " trustedChat=PASS untrusted=REJECTED plaintext=REJECTED");
        } finally {
            if (alice != null) alice.close(); if (bob != null) bob.close(); ChatServer.stop(port); server.join(2000);
            restoreProperty("lanlink.keystore", oldStore); restoreProperty("lanlink.storepass", oldPassword);
            try (var paths = Files.walk(dir)) { paths.sorted(Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) { } }); }
        }
    }

    private SSLContext clientContext(Path trustFile, String password) throws Exception {
        KeyStore trust = KeyStore.getInstance("PKCS12"); try (InputStream input = Files.newInputStream(trustFile)) { trust.load(input, password.toCharArray()); }
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); managers.init(trust);
        SSLContext context = SSLContext.getInstance("TLS"); context.init(null, managers.getTrustManagers(), new SecureRandom()); return context;
    }

    private SSLSocket tlsConnect(SSLContext context, int port) throws Exception {
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket("127.0.0.1", port); SSLParameters parameters = socket.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS"); parameters.setProtocols(Arrays.stream(socket.getSupportedProtocols()).filter(p -> p.equals("TLSv1.3") || p.equals("TLSv1.2")).toArray(String[]::new));
        socket.setSSLParameters(parameters); socket.startHandshake(); return socket;
    }

    private String tlsJoin(SSLSocket socket, String name) throws Exception {
        writeTls(socket, "JOIN\t" + Protocol.enc(name)); String[] identity = Protocol.fields(Protocol.read(new DataInputStream(socket.getInputStream())));
        assertEquals("IDENTITY", identity[0]); return identity[1];
    }

    private void writeTls(SSLSocket socket, String frame) throws IOException { socket.getOutputStream().write(Protocol.frame(frame)); socket.getOutputStream().flush(); }

    private String[] readUntil(SSLSocket socket, String command) throws Exception {
        DataInputStream input = new DataInputStream(socket.getInputStream()); long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (System.nanoTime() < deadline) { String[] fields = Protocol.fields(Protocol.read(input)); if (fields[0].equals(command)) return fields; }
        throw new AssertionError("Timed out waiting for TLS frame " + command);
    }

    private void waitForListener(int port, AtomicReference<Throwable> failure) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (failure.get() != null) throw new AssertionError("TLS server failed to start", failure.get());
            try (Socket ignored = new Socket("127.0.0.1", port)) { return; } catch (IOException ignored) { Thread.sleep(60); }
        }
        throw new AssertionError("TLS server did not start in time");
    }

    private void runKeytool(String... args) throws Exception {
        String exe = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "keytool.exe" : "keytool";
        Path keytool = Path.of(System.getProperty("java.home"), "bin", exe); List<String> command = new ArrayList<>(); command.add(keytool.toString()); command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start(); String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "keytool failed: " + output);
    }

    private static void restoreProperty(String key, String value) { if (value == null) System.clearProperty(key); else System.setProperty(key, value); }

    private static void sendUdp(DatagramSocket socket, String value, InetAddress address, int port) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8); socket.send(new DatagramPacket(data, data.length, address, port));
    }
    private static String receiveUdp(DatagramSocket socket) throws IOException {
        byte[] buffer = new byte[256]; DatagramPacket packet = new DatagramPacket(buffer, buffer.length); socket.receive(packet);
        System.out.println("UDP test response=" + new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8) + " endpoint=" + packet.getSocketAddress());
        return new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
    }

    private TestClient connectWhenReady(int port) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        IOException last = null;
        while (System.nanoTime() < deadline) try { return new TestClient(port); } catch (IOException ex) { last = ex; Thread.sleep(80); }
        throw new AssertionError("SYNQ " + port + " server did not start in time; last connect error=" + last, last);
    }

    private int availableTcpAndUdpPair() throws IOException {
        for (int attempt = 0; attempt < 100; attempt++) try (ServerSocket tcp = new ServerSocket(0)) {
            int port = tcp.getLocalPort(); if (port >= 65535) continue;
            try (DatagramSocket udp = new DatagramSocket(port + 1)) { return port; }
            catch (IOException ignored) { }
        }
        throw new IOException("Could not find an available TCP/UDP port pair");
    }

    private static final class TestClient implements Closeable {
        final Socket socket = new Socket(); final DataInputStream input; final OutputStream output; final Queue<String[]> pending = new ArrayDeque<>();
        TestClient(int port) throws IOException { socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1000); socket.setSoTimeout(120); input = new DataInputStream(socket.getInputStream()); output = socket.getOutputStream(); }
        // The NIO server requires a session token from the TLS login service; tests issue one directly (classic ignores it).
        void join(String name) throws IOException { send("JOIN\t" + Protocol.enc(name) + "\t" + TokenStore.shared().issue(name, Role.USER, InetAddress.getLoopbackAddress()).token()); }
        void send(String frame) throws IOException { output.write(Protocol.frame(frame)); output.flush(); }
        void sendFragmented(String frame, int chunkSize) throws Exception { byte[] bytes = Protocol.frame(frame); for (int i = 0; i < bytes.length; i += chunkSize) { output.write(bytes, i, Math.min(chunkSize, bytes.length - i)); output.flush(); Thread.sleep(2); } }
        String[] await(String command, Duration timeout) throws Exception {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < deadline) {
                for (Iterator<String[]> it = pending.iterator(); it.hasNext();) { String[] fields = it.next(); if (fields[0].equals(command)) { it.remove(); return fields; } }
                try { String[] fields = Protocol.fields(Protocol.read(input)); if (fields[0].equals(command)) return fields; pending.add(fields); }
                catch (SocketTimeoutException ignored) { }
            }
            throw new AssertionError("Timed out waiting for " + command);
        }
        void assertNo(String command, Duration duration) throws Exception {
            long deadline = System.nanoTime() + duration.toNanos();
            while (System.nanoTime() < deadline) {
                for (String[] fields : pending) assertNotEquals(command, fields[0], "unexpected " + command + " for unrelated user");
                try { String[] fields = Protocol.fields(Protocol.read(input)); assertNotEquals(command, fields[0], "unexpected " + command + " for unrelated user"); pending.add(fields); }
                catch (SocketTimeoutException ignored) { }
            }
        }
        @Override public void close() throws IOException { socket.close(); }
    }
}
