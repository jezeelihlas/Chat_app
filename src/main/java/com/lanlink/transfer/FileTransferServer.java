package com.lanlink.transfer;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;
import com.lanlink.security.TokenStore;
import com.lanlink.server.Log;
import com.lanlink.server.Sessions;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TCP file service (default chat port + 2 = 5002), M3.
 *
 *  - an acceptor thread accepts connections and submits each one as a {@code Callable<TransferResult>}
 *    to a fixed pool of 4 worker threads; a 5th simultaneous transfer waits in the pool's queue;
 *  - a results thread takes finished {@code Future}s from an ExecutorCompletionService and logs them;
 *  - uploads are read in 64 KiB chunks while a SHA-256 digest is computed and compared with the
 *    sender's hash; the recipient gets a FILE_OFFER over chat and downloads (and verifies) the file;
 *  - a synchronized {@link TransferRegistry} tracks active/completed transfers and total bytes.
 *
 * Protocol (text frames use the chat framing; raw file bytes follow the header):
 *   UPLOAD token senderSession recipientSession fileName size sha256
 *     -> UPLOAD_READY transferId | UPLOAD_FAILED reason ; then size raw bytes ; -> UPLOAD_OK transferId sha256 | UPLOAD_FAILED reason
 *   DOWNLOAD token transferId  -> FILE transferId fileName size sha256 + raw bytes | DOWNLOAD_FAILED reason
 */
public final class FileTransferServer implements AutoCloseable {
    public static final long MAX_BYTES = 20L * 1024 * 1024; // 20 MB
    public static final int CHUNK_BYTES = 64 * 1024;
    private static final int WORKERS = 4;
    private static final int SOCKET_TIMEOUT_MILLIS = 30_000;
    private static final long OFFER_LIFETIME_MILLIS = 15 * 60_000;

    private record Offer(String transferId, Path file, String fileName, long size, String sha256,
                         String senderName, String recipientUsername, long createdAtMillis) { }

    private final ServerSocket serverSocket;
    private final ExecutorService workers;
    private final CompletionService<TransferResult> completions;
    private final TokenStore tokens;
    private final TransferRegistry registry;
    private final Path storage;
    private final long chunkDelayMillis;
    private final Map<String, Offer> offers = new ConcurrentHashMap<>();
    private final AtomicInteger connectionCount = new AtomicInteger();

    private FileTransferServer(ServerSocket serverSocket, TokenStore tokens, TransferRegistry registry, Path storage, long chunkDelayMillis) {
        this.serverSocket = serverSocket;
        this.tokens = tokens;
        this.registry = registry;
        this.storage = storage;
        this.chunkDelayMillis = chunkDelayMillis;
        AtomicInteger number = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(WORKERS, task -> { // exactly 4 threads; extra tasks wait in the queue
            Thread thread = new Thread(task, "synq-file-worker-" + number.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.completions = new ExecutorCompletionService<>(workers);
    }

    /** @param chunkDelayMillis demo slow-down per 64 KiB chunk (-Dsynq.demo.chunkDelayMs) so the pool limit is visible */
    public static FileTransferServer start(String bindHost, int port, TokenStore tokens, TransferRegistry registry, long chunkDelayMillis) throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(bindHost == null || bindHost.isBlank() || bindHost.equals("0.0.0.0")
                ? new InetSocketAddress(port) : new InetSocketAddress(InetAddress.getByName(bindHost), port), 50);
        Path storage = Files.createTempDirectory("synq-transfers");
        FileTransferServer server = new FileTransferServer(socket, tokens, registry, storage, chunkDelayMillis);
        Thread acceptor = new Thread(server::acceptLoop, "synq-file-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
        Thread results = new Thread(server::resultLoop, "synq-file-results");
        results.setDaemon(true);
        results.start();
        return server;
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public TransferRegistry registry() {
        return registry;
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                expireOldOffers();
                completions.submit(new TransferTask(socket, connectionCount.incrementAndGet())); // Callable<TransferResult>
                ThreadPoolExecutor pool = (ThreadPoolExecutor) workers;
                Log.info("FILE connection from " + socket.getRemoteSocketAddress() + " -> pool: " + pool.getActiveCount() + "/" + WORKERS
                        + " workers busy, " + pool.getQueue().size() + " waiting in queue");
            } catch (IOException ex) {
                if (!serverSocket.isClosed()) Log.warn("File service accept failed: " + ex.getMessage());
            } catch (java.util.concurrent.RejectedExecutionException closing) {
                return;
            }
        }
    }

    /** Takes each Future as soon as its transfer finishes (in completion order, not submission order). */
    private void resultLoop() {
        while (!serverSocket.isClosed()) {
            try {
                Future<TransferResult> finished = completions.take(); // blocks until some transfer is done
                TransferResult result = finished.get();               // already complete: returns immediately
                Log.info(String.format("FILE %s %s '%s' %,d bytes in %d ms on %s: %s",
                        result.direction().toUpperCase(), result.ok() ? "OK" : "FAILED", result.fileName(), result.bytes(),
                        result.millis(), result.thread(), result.message()));
                if (result.direction().equals("upload")) logRegistry();
            } catch (InterruptedException ex) {
                return;
            } catch (ExecutionException ex) {
                Log.warn("File transfer task crashed: " + ex.getCause());
            }
        }
    }

    private void logRegistry() {
        TransferRegistry.Snapshot now = registry.snapshot();
        long total = now.totalBytes(), expected = now.expectedBytes();
        int running = now.active();
        // Only compare when nothing is running: an active transfer's bytes are in the counter but not yet in "expected".
        String verdict = running > 0 ? running + " still running, total checked when all finish"
                : total == expected ? "consistent (every chunk counted)"
                : "LOST UPDATES: " + String.format("%,d", expected - total) + " bytes missing (race condition"
                + (registry.unsynchronizedDemo() ? ", -Dsynq.demo.unsync=true" : "") + ")";
        Log.info(String.format("[transfers] active=%d completed=%d registry.totalBytes=%,d expected=%,d -> %s",
                running, now.completed(), total, expected, verdict));
    }

    private void expireOldOffers() {
        long cutoff = System.currentTimeMillis() - OFFER_LIFETIME_MILLIS;
        offers.values().removeIf(offer -> {
            if (offer.createdAtMillis() >= cutoff) return false;
            try { Files.deleteIfExists(offer.file()); } catch (IOException ignored) { }
            return true;
        });
    }

    @Override public void close() {
        try { serverSocket.close(); } catch (IOException ignored) { }
        workers.shutdownNow();
        for (Offer offer : offers.values()) { try { Files.deleteIfExists(offer.file()); } catch (IOException ignored) { } }
        try { Files.deleteIfExists(storage); } catch (IOException ignored) { }
    }

    /** One connection = one upload or one download, run by a pool thread. */
    private final class TransferTask implements Callable<TransferResult> {
        private final Socket socket;
        private final int number;

        TransferTask(Socket socket, int number) {
            this.socket = socket;
            this.number = number;
        }

        @Override public TransferResult call() {
            long started = System.nanoTime();
            try (socket) {
                socket.setSoTimeout(SOCKET_TIMEOUT_MILLIS); // a silent client cannot hold a worker forever
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), CHUNK_BYTES));
                OutputStream out = new BufferedOutputStream(socket.getOutputStream(), CHUNK_BYTES);
                String[] header = Protocol.fields(Protocol.read(in));
                return switch (header[0]) {
                    case Frames.UPLOAD -> upload(header, in, out, started);
                    case Frames.DOWNLOAD -> download(header, out, started);
                    default -> TransferResult.failed("-", "unknown", "-", 0, "unknown request " + header[0], started);
                };
            } catch (IOException | RuntimeException ex) {
                return TransferResult.failed("#" + number, "upload", "-", 0, "connection error: " + ex.getMessage(), started);
            }
        }

        private TransferResult upload(String[] h, DataInputStream in, OutputStream out, long started) throws IOException {
            if (h.length != 7) return refuse(out, Frames.UPLOAD_FAILED, "Malformed UPLOAD header", started);
            TokenStore.Result login = tokens.validate(h[1], socket.getInetAddress());
            if (!login.ok()) return refuse(out, Frames.UPLOAD_FAILED, "Login required: " + login.problem(), started);
            Sessions.Session sender = Sessions.find(h[2]).orElse(null);
            if (sender == null || !sender.username().equals(login.grant().username())) {
                return refuse(out, Frames.UPLOAD_FAILED, "Sender session does not belong to this login", started);
            }
            Sessions.Session recipient = Sessions.find(h[3]).orElse(null);
            if (recipient == null) return refuse(out, Frames.UPLOAD_FAILED, "Recipient is not online", started);
            String fileName = safeFileName(Protocol.dec(h[4]));
            long size;
            try { size = Long.parseLong(h[5]); } catch (NumberFormatException ex) { return refuse(out, Frames.UPLOAD_FAILED, "Bad size", started); }
            if (size < 0) return refuse(out, Frames.UPLOAD_FAILED, "Bad size", started);
            if (size > MAX_BYTES) {
                return refuse(out, Frames.UPLOAD_FAILED, String.format("%s is %.1f MB; the limit is 20 MB", fileName, size / 1048576.0), started);
            }
            String announcedSha = h[6];
            if (!Checksums.isSha256Hex(announcedSha)) return refuse(out, Frames.UPLOAD_FAILED, "Bad SHA-256", started);

            String transferId = UUID.randomUUID().toString().substring(0, 13);
            String route = sender.displayName() + " -> " + recipient.displayName();
            registry.begin(transferId, fileName, size, route);
            Log.info("FILE UPLOAD start id=" + transferId + " '" + fileName + "' " + size + " bytes " + route + " thread=" + Thread.currentThread().getName());
            sendFrame(out, Frames.UPLOAD_READY + "\t" + transferId); // the worker is ready: the client may now stream bytes

            Path part = storage.resolve(transferId + ".part");
            MessageDigest digest = Checksums.sha256();
            long received = 0; // thread-confined count, always correct
            byte[] chunk = new byte[CHUNK_BYTES];
            try (OutputStream file = Files.newOutputStream(part)) {
                while (received < size) {
                    int want = (int) Math.min(CHUNK_BYTES, size - received);
                    int got = in.readNBytes(chunk, 0, want); // one 64 KiB chunk (or the final, shorter one)
                    if (got < want) throw new EOFException("upload ended after " + (received + got) + " of " + size + " bytes");
                    digest.update(chunk, 0, got);
                    file.write(chunk, 0, got);
                    received += got;
                    registry.addBytes(got); // shared counter: synchronized (or racy in the demo)
                    if (chunkDelayMillis > 0) sleep(chunkDelayMillis); // demo: slow reader -> TCP flow control slows the sender too
                }
            } catch (IOException ex) {
                Files.deleteIfExists(part);
                TransferResult failed = TransferResult.failed(transferId, "upload", fileName, received, ex.getMessage(), started);
                registry.complete(failed, received);
                return failed;
            }
            String actualSha = Checksums.hex(digest.digest());
            if (!actualSha.equals(announcedSha)) {
                Files.deleteIfExists(part);
                sendFrame(out, Frames.UPLOAD_FAILED + "\t" + Protocol.enc("Checksum mismatch: the file was corrupted in transit"));
                TransferResult failed = TransferResult.failed(transferId, "upload", fileName, received, "SHA-256 mismatch", started);
                registry.complete(failed, received);
                return failed;
            }
            offers.put(transferId, new Offer(transferId, part, fileName, size, actualSha, sender.displayName(), recipient.username(), System.currentTimeMillis()));
            sendFrame(out, Frames.UPLOAD_OK + "\t" + transferId + "\t" + actualSha);
            // Tell the recipient over its chat connection (NIO: queued onto the selector thread).
            Sessions.send(recipient.id(), Frames.FILE_OFFER + "\t" + transferId + "\t" + sender.id() + "\t" + Protocol.enc(sender.displayName())
                    + "\t" + Protocol.enc(fileName) + "\t" + size + "\t" + actualSha);
            TransferResult result = new TransferResult(transferId, "upload", fileName, received, actualSha, true,
                    "SHA-256 verified, offered to " + recipient.displayName(), Thread.currentThread().getName(), TransferResult.elapsed(started));
            registry.complete(result, received);
            return result;
        }

        private TransferResult download(String[] h, OutputStream out, long started) throws IOException {
            if (h.length != 3) return refuse(out, Frames.DOWNLOAD_FAILED, "Malformed DOWNLOAD", started);
            TokenStore.Result login = tokens.validate(h[1], socket.getInetAddress());
            if (!login.ok()) return refuse(out, Frames.DOWNLOAD_FAILED, "Login required: " + login.problem(), started);
            Offer offer = offers.get(h[2]);
            if (offer == null) return refuse(out, Frames.DOWNLOAD_FAILED, "Unknown or expired transfer", started);
            if (!offer.recipientUsername().equals(login.grant().username())) return refuse(out, Frames.DOWNLOAD_FAILED, "This file was not sent to you", started);
            sendFrameNoFlush(out, Frames.FILE + "\t" + offer.transferId() + "\t" + Protocol.enc(offer.fileName()) + "\t" + offer.size() + "\t" + offer.sha256());
            try (InputStream file = Files.newInputStream(offer.file())) {
                file.transferTo(out); // raw bytes follow the header
            }
            out.flush();
            offers.remove(offer.transferId());
            Files.deleteIfExists(offer.file());
            return new TransferResult(offer.transferId(), "download", offer.fileName(), offer.size(), offer.sha256(), true,
                    "sent to " + offer.recipientUsername(), Thread.currentThread().getName(), TransferResult.elapsed(started));
        }

        private TransferResult refuse(OutputStream out, String frame, String reason, long started) {
            try { sendFrame(out, frame + "\t" + Protocol.enc(reason)); } catch (IOException ignored) { }
            return TransferResult.failed("-", frame.startsWith("UPLOAD") ? "upload" : "download", "-", 0, reason, started);
        }
    }

    private static void sendFrame(OutputStream out, String frame) throws IOException {
        sendFrameNoFlush(out, frame);
        out.flush();
    }

    private static void sendFrameNoFlush(OutputStream out, String frame) throws IOException {
        out.write(Protocol.frame(frame));
    }

    private static void sleep(long millis) {
        try { Thread.sleep(millis); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
    }

    /** Keeps only the last path segment and replaces characters Windows does not allow. */
    static String safeFileName(String name) {
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        base = base.replaceAll("[\\p{Cntrl}<>:\"|?*]", "_").strip();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) base = "file";
        return base.length() > 120 ? base.substring(base.length() - 120) : base;
    }
}
