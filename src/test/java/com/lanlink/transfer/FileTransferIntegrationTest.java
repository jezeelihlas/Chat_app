package com.lanlink.transfer;

import com.lanlink.protocol.Protocol;
import com.lanlink.security.Role;
import com.lanlink.security.TokenStore;
import com.lanlink.server.ChatServer;
import com.lanlink.support.TestChatClient;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** M3 end to end: upload -> FILE_OFFER over NIO chat -> download, SHA-256 checked on both sides; refusals. */
class FileTransferIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(5);

    @Test void uploadOfferDownloadWithVerifiedChecksumAndRefusals() throws Exception {
        int chatPort = TestChatClient.freeTcpUdpPair();
        int filePort;
        try (ServerSocket probe = new ServerSocket(0)) { filePort = probe.getLocalPort(); }
        Thread chat = new Thread(() -> { try { ChatServer.start("nio", "127.0.0.1", chatPort); } catch (Exception ex) { ex.printStackTrace(); } }, "file-test-chat");
        chat.setDaemon(true);
        chat.start();
        TokenStore tokens = TokenStore.shared();
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        Path work = Files.createTempDirectory("synq-file-test");
        FileTransferServer files = FileTransferServer.start("127.0.0.1", filePort, tokens, new TransferRegistry(false, 0), 0);
        try (TestChatClient alice = TestChatClient.connectWhenReady(chatPort); TestChatClient bob = new TestChatClient(chatPort)) {
            String aliceToken = tokens.issue("alice", Role.USER, loopback).token();
            String bobToken = tokens.issue("bob", Role.USER, loopback).token();
            String aliceId = alice.join("alice", aliceToken);
            String bobId = bob.join("bob", bobToken);

            byte[] content = new byte[1_500_000];
            ThreadLocalRandom.current().nextBytes(content);
            Path source = Files.write(work.resolve("report.bin"), content);

            try (FileTransferClient aliceFiles = new FileTransferClient(loopback, filePort, aliceToken, aliceId, work.resolve("alice-downloads"));
                 FileTransferClient bobFiles = new FileTransferClient(loopback, filePort, bobToken, bobId, work.resolve("bob-downloads"))) {
                FileTransferClient.Transfer upload = aliceFiles.upload(source, bobId, "bob");
                TransferResult sent = upload.future().get(10, TimeUnit.SECONDS); // Future from the client's ExecutorService
                assertTrue(sent.ok(), sent.message());
                assertEquals(Checksums.sha256Hex(content), sent.sha256());

                String[] offer = bob.await("FILE_OFFER", WAIT); // pushed over bob's NIO chat connection
                assertEquals(aliceId, offer[2]);
                assertEquals("report.bin", Protocol.dec(offer[4]));
                assertEquals(String.valueOf(content.length), offer[5]);

                FileTransferClient.Transfer download = bobFiles.download(offer[1], Protocol.dec(offer[4]), Long.parseLong(offer[5]), offer[6], "alice");
                TransferResult received = download.future().get(10, TimeUnit.SECONDS);
                assertTrue(received.ok(), received.message());
                assertArrayEquals(content, Files.readAllBytes(download.savedTo()), "bytes identical after the round trip");

                assertThrows(IllegalArgumentException.class, () -> aliceFiles.upload(sparseFile(work.resolve("big.bin"), 21L * 1024 * 1024), bobId, "bob"),
                        "client refuses > 20 MB before connecting");
            }

            // Server-side checks, with hand-written headers.
            assertTrue(uploadHeader(filePort, aliceToken, aliceId, bobId, 21L * 1024 * 1024, "0".repeat(64)).contains("the limit is 20 MB"));
            assertTrue(uploadHeader(filePort, "forged-token", aliceId, bobId, 10, "0".repeat(64)).startsWith("Login required"));
            assertTrue(uploadHeader(filePort, bobToken, aliceId, bobId, 10, "0".repeat(64)).contains("does not belong"), "bob cannot upload as alice's session");
            assertEquals("Checksum mismatch: the file was corrupted in transit", uploadWithWrongChecksum(filePort, aliceToken, aliceId, bobId));
            assertEquals(2, files.registry().completedCount(), "the good upload and the corrupted one");
            assertEquals(files.registry().expectedBytes(), files.registry().totalBytes());
        } finally {
            files.close();
            ChatServer.stop(chatPort);
            chat.join(2000);
            try (var paths = Files.walk(work)) { paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
    }

    private static Path sparseFile(Path path, long size) throws Exception {
        try (var file = new java.io.RandomAccessFile(path.toFile(), "rw")) { file.setLength(size); }
        return path;
    }

    /** Sends only an UPLOAD header and returns the server's refusal reason (or the reply command). */
    private static String uploadHeader(int port, String token, String sender, String recipient, long size, String sha) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(Protocol.frame("UPLOAD\t" + token + "\t" + sender + "\t" + recipient + "\t" + Protocol.enc("x.bin") + "\t" + size + "\t" + sha));
            out.flush();
            String[] reply = Protocol.fields(Protocol.read(new DataInputStream(socket.getInputStream())));
            return reply[0].equals("UPLOAD_FAILED") ? Protocol.dec(reply[1]) : reply[0];
        }
    }

    private static String uploadWithWrongChecksum(int port, String token, String sender, String recipient) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            byte[] body = "hello".getBytes();
            out.write(Protocol.frame("UPLOAD\t" + token + "\t" + sender + "\t" + recipient + "\t" + Protocol.enc("x.txt") + "\t" + body.length + "\t" + Checksums.sha256Hex("HELLO".getBytes())));
            out.flush();
            assertEquals("UPLOAD_READY", Protocol.fields(Protocol.read(in))[0]);
            out.write(body);
            out.flush();
            String[] reply = Protocol.fields(Protocol.read(in));
            assertEquals("UPLOAD_FAILED", reply[0]);
            return Protocol.dec(reply[1]);
        }
    }
}
