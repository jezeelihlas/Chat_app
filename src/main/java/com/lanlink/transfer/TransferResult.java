package com.lanlink.transfer;

/**
 * Outcome of one file transfer, returned by its Callable and read through its Future.
 *
 * @param direction "upload" (sender to server) or "download" (server to recipient)
 * @param thread    worker thread that ran the transfer (shows the pool at work)
 */
public record TransferResult(String transferId, String direction, String fileName, long bytes, String sha256,
                             boolean ok, String message, String thread, long millis) {

    static TransferResult failed(String transferId, String direction, String fileName, long bytes, String message, long startedNanos) {
        return new TransferResult(transferId, direction, fileName, bytes, "", false, message, Thread.currentThread().getName(), elapsed(startedNanos));
    }

    static long elapsed(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
