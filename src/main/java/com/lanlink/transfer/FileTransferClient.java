package com.lanlink.transfer;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Client side of the file service (M3). Each upload/download is a Callable submitted to this
 * client's own ExecutorService; the UI keeps the returned Future and polls it, so the Swing
 * event thread never waits on the network.
 */
public final class FileTransferClient implements AutoCloseable {
    public static final long MAX_BYTES = FileTransferServer.MAX_BYTES;
    private static final int CLIENT_THREADS = 6; // more than the server's 4, so the server pool is the visible limit

    public enum Direction { UPLOAD, DOWNLOAD }

    /** Live progress of one transfer; written by the worker thread, read by the UI timer. */
    public static final class Transfer {
        private final Direction direction;
        private final String fileName;
        private final String peerName;
        private final long size;
        private volatile long bytesDone;
        private volatile String phase = "Queued on this computer";
        private volatile Path savedTo;
        private Future<TransferResult> future;

        Transfer(Direction direction, String fileName, String peerName, long size) {
            this.direction = direction;
            this.fileName = fileName;
            this.peerName = peerName;
            this.size = size;
        }

        public Direction direction() { return direction; }
        public String fileName() { return fileName; }
        public String peerName() { return peerName; }
        public long size() { return size; }
        public long bytesDone() { return bytesDone; }
        public String phase() { return phase; }
        public Path savedTo() { return savedTo; }
        public Future<TransferResult> future() { return future; }
        public int percent() { return size == 0 ? 100 : (int) Math.min(100, bytesDone * 100 / size); }
    }

    private final ExecutorService pool;
    private final InetAddress server;
    private final int port;
    private final String token;
    private final String sessionId;
    private final Path downloadDirectory;

    public FileTransferClient(InetAddress server, int port, String token, String sessionId, Path downloadDirectory) {
        this.server = server;
        this.port = port;
        this.token = token;
        this.sessionId = sessionId;
        this.downloadDirectory = downloadDirectory;
        AtomicInteger number = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(CLIENT_THREADS, task -> {
            Thread thread = new Thread(task, "synq-transfer-" + number.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    public int port() {
        return port;
    }

    /** @throws IllegalArgumentException if the file is larger than 20 MB (checked before any network work) */
    public Transfer upload(Path file, String recipientSessionId, String recipientName) throws IOException {
        long size = Files.size(file);
        String name = file.getFileName().toString();
        if (size > MAX_BYTES) throw new IllegalArgumentException(String.format("%s is %.1f MB; the limit is 20 MB", name, size / 1048576.0));
        Transfer transfer = new Transfer(Direction.UPLOAD, name, recipientName, size);
        transfer.future = pool.submit(() -> uploadNow(file, recipientSessionId, transfer)); // Callable<TransferResult>
        return transfer;
    }

    public Transfer download(String transferId, String fileName, long size, String expectedSha256, String senderName) {
        Transfer transfer = new Transfer(Direction.DOWNLOAD, fileName, senderName, size);
        transfer.future = pool.submit(() -> downloadNow(transferId, expectedSha256, transfer));
        return transfer;
    }

    private TransferResult uploadNow(Path path, String recipientSessionId, Transfer transfer) throws IOException {
        long started = System.nanoTime();
        transfer.phase = "Computing SHA-256";
        String sha = Checksums.sha256Hex(path);
        transfer.phase = "Connecting";
        try (Socket socket = connect()) {
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), FileTransferServer.CHUNK_BYTES);
            out.write(Protocol.frame(Frames.UPLOAD + "\t" + token + "\t" + sessionId + "\t" + recipientSessionId + "\t"
                    + Protocol.enc(transfer.fileName) + "\t" + transfer.size + "\t" + sha));
            out.flush();
            transfer.phase = "Waiting for a free server worker";
            String[] ready = Protocol.fields(Protocol.read(in)); // blocks while the server's 4 workers are busy
            if (!ready[0].equals(Frames.UPLOAD_READY)) return failed(transfer, reason(ready), started);
            transfer.phase = "Sending";
            byte[] buffer = new byte[FileTransferServer.CHUNK_BYTES];
            try (InputStream file = Files.newInputStream(path)) {
                int read;
                while ((read = file.read(buffer)) > 0) {
                    out.write(buffer, 0, read); // blocks when the server reads slowly (TCP flow control)
                    transfer.bytesDone += read;
                }
            }
            out.flush();
            transfer.phase = "Server verifying SHA-256";
            String[] done = Protocol.fields(Protocol.read(in));
            if (!done[0].equals(Frames.UPLOAD_OK)) return failed(transfer, reason(done), started);
            transfer.phase = "Delivered, SHA-256 verified by the server";
            return new TransferResult(done[1], "upload", transfer.fileName, transfer.size, sha, true,
                    "SHA-256 verified by the server", Thread.currentThread().getName(), TransferResult.elapsed(started));
        }
    }

    private TransferResult downloadNow(String transferId, String expectedSha, Transfer transfer) throws IOException {
        long started = System.nanoTime();
        transfer.phase = "Connecting";
        try (Socket socket = connect()) {
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), FileTransferServer.CHUNK_BYTES));
            OutputStream out = socket.getOutputStream();
            out.write(Protocol.frame(Frames.DOWNLOAD + "\t" + token + "\t" + transferId));
            out.flush();
            transfer.phase = "Waiting for a free server worker";
            String[] header = Protocol.fields(Protocol.read(in));
            if (!header[0].equals(Frames.FILE) || header.length != 5) return failed(transfer, reason(header), started);
            long size = Long.parseLong(header[3]);
            Files.createDirectories(downloadDirectory);
            Path target = uniqueTarget(FileTransferServer.safeFileName(Protocol.dec(header[2])));
            Path part = target.resolveSibling(target.getFileName() + ".part");
            MessageDigest digest = Checksums.sha256();
            transfer.phase = "Receiving";
            byte[] buffer = new byte[FileTransferServer.CHUNK_BYTES];
            try (OutputStream file = Files.newOutputStream(part)) {
                long remaining = size;
                while (remaining > 0) {
                    int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (read < 0) throw new EOFException("download ended early");
                    digest.update(buffer, 0, read);
                    file.write(buffer, 0, read);
                    remaining -= read;
                    transfer.bytesDone += read;
                }
            }
            String actual = Checksums.hex(digest.digest());
            // The receiver recomputes SHA-256 and compares it with the hash the sender announced.
            if (!actual.equals(expectedSha) || !actual.equals(header[4])) {
                Files.deleteIfExists(part);
                return failed(transfer, "Checksum mismatch: file discarded", started);
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            transfer.savedTo = target;
            transfer.phase = "Received, SHA-256 verified";
            return new TransferResult(transferId, "download", transfer.fileName, size, actual, true,
                    "SHA-256 verified, saved to " + target, Thread.currentThread().getName(), TransferResult.elapsed(started));
        }
    }

    private Socket connect() throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(server, port), 5000);
        socket.setSoTimeout(120_000); // generous: the server may queue this transfer behind four others
        return socket;
    }

    private Path uniqueTarget(String fileName) {
        Path target = downloadDirectory.resolve(fileName);
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName, extension = dot > 0 ? fileName.substring(dot) : "";
        for (int copy = 1; Files.exists(target); copy++) target = downloadDirectory.resolve(stem + " (" + copy + ")" + extension);
        return target;
    }

    private static String reason(String[] reply) {
        return reply.length > 1 && (reply[0].endsWith("_FAILED")) ? Protocol.dec(reply[1]) : "unexpected reply " + reply[0];
    }

    private static TransferResult failed(Transfer transfer, String message, long started) {
        transfer.phase = "Failed: " + message;
        return TransferResult.failed("-", transfer.direction == Direction.UPLOAD ? "upload" : "download", transfer.fileName, transfer.bytesDone, message, started);
    }

    @Override public void close() {
        pool.shutdownNow();
    }
}
