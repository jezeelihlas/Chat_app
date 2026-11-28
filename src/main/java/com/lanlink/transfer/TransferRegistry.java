package com.lanlink.transfer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared bookkeeping for the file service: active transfers, completed transfers and a running
 * total of bytes received. Up to four worker threads update it at the same time, so every method
 * is {@code synchronized} (one thread at a time holds this object's monitor).
 *
 * Race-condition demo (-Dsynq.demo.unsync=true): {@link #addBytes} then uses an unsynchronized
 * read-modify-write of {@code totalBytes}. Two workers can read the same old value and both write
 * back "old + n", so one update is lost and the total ends up too small. The optional pause
 * (-Dsynq.demo.raceWindowMs, default 2 ms when unsync is on) only widens the window between the read
 * and the write so the lost updates appear every time; the same pause inside the synchronized
 * version is still correct.
 */
public final class TransferRegistry {
    public record Active(String transferId, String fileName, long size, String route) { }

    private final boolean unsynchronizedDemo;
    private final long raceWindowMillis;
    private final Map<String, Active> active = new LinkedHashMap<>();
    private final List<TransferResult> completed = new ArrayList<>();
    private long totalBytes;    // shared counter updated by every worker
    private long expectedBytes; // sum of each transfer's own (thread-confined) byte count, added once at the end

    public TransferRegistry(boolean unsynchronizedDemo, long raceWindowMillis) {
        this.unsynchronizedDemo = unsynchronizedDemo;
        this.raceWindowMillis = raceWindowMillis;
    }

    /** -Dsynq.demo.unsync=true and -Dsynq.demo.raceWindowMs=N. */
    public static TransferRegistry fromSettings() {
        boolean unsync = Boolean.getBoolean("synq.demo.unsync");
        long window = Long.getLong("synq.demo.raceWindowMs", unsync ? 2 : 0);
        return new TransferRegistry(unsync, window);
    }

    public boolean unsynchronizedDemo() {
        return unsynchronizedDemo;
    }

    public synchronized void begin(String transferId, String fileName, long size, String route) {
        active.put(transferId, new Active(transferId, fileName, size, route));
    }

    /** Called by a worker after each chunk it receives. */
    public void addBytes(long count) {
        if (unsynchronizedDemo) addBytesUnsynchronized(count);
        else addBytesSynchronized(count);
    }

    private synchronized void addBytesSynchronized(long count) {
        long before = totalBytes;     // read
        pauseForDemo();
        totalBytes = before + count;  // write: no other thread can run between the read and this line
    }

    private void addBytesUnsynchronized(long count) {
        long before = totalBytes;     // read   <- another worker may read the same value here...
        pauseForDemo();
        totalBytes = before + count;  // write  <- ...and both write "before + count": one update is lost
    }

    private void pauseForDemo() {
        if (raceWindowMillis <= 0) return;
        try {
            Thread.sleep(raceWindowMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** @param ownBytes the bytes this transfer counted in a local variable (thread-confined, always right) */
    public synchronized void complete(TransferResult result, long ownBytes) {
        active.remove(result.transferId());
        completed.add(result);
        expectedBytes += ownBytes;
    }

    public synchronized int activeCount() {
        return active.size();
    }

    public synchronized int completedCount() {
        return completed.size();
    }

    public synchronized long totalBytes() {
        return totalBytes;
    }

    public synchronized long expectedBytes() {
        return expectedBytes;
    }

    public synchronized List<Active> activeTransfers() {
        return List.copyOf(active.values());
    }

    /** All counters read under one lock, so they are consistent with each other. */
    public record Snapshot(int active, int completed, long totalBytes, long expectedBytes) { }

    public synchronized Snapshot snapshot() {
        return new Snapshot(active.size(), completed.size(), totalBytes, expectedBytes);
    }
}
