package com.lanlink.udp;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Per-session statistics for UDP heartbeats.
 *
 * Every HEARTBEAT carries a sequence number that the client increases by one. UDP guarantees
 * neither delivery nor order, so the server can only infer what happened:
 *  - a jump (5 -> 8) means 6 and 7 are missing (counted as missed),
 *  - a missing number that turns up later is out of order (missed - 1, outOfOrder + 1),
 *  - a number seen before is a duplicate.
 * A session with no heartbeat for {@link #AWAY_AFTER_MILLIS} is shown as "away" in the roster.
 */
public final class HeartbeatMonitor {
    public static final long AWAY_AFTER_MILLIS = 10_000;
    private static final int MAX_REMEMBERED_GAPS = 1024;
    private static final HeartbeatMonitor SHARED = new HeartbeatMonitor(AWAY_AFTER_MILLIS);

    public record Stats(long received, long missed, long outOfOrder, long duplicates, long highestSeq) {
        /** Missed as a share of all heartbeats the client sent so far (as far as the server can tell). */
        public double lossPercent() {
            long expected = received + missed;
            return expected == 0 ? 0 : 100.0 * missed / expected;
        }
    }

    private static final class Entry {
        long lastSeenMillis;
        long highest = -1;
        long received, missed, outOfOrder, duplicates;
        final Set<Long> gaps = new HashSet<>();
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final long awayAfterMillis;

    public HeartbeatMonitor(long awayAfterMillis) {
        this.awayAfterMillis = awayAfterMillis;
    }

    /** The monitor shared by the UDP service and the chat servers of one process. */
    public static HeartbeatMonitor shared() {
        return SHARED;
    }

    /** A chat session joined: it gets AWAY_AFTER of grace before its first heartbeat is due. */
    public synchronized void sessionStarted(String sessionId, long nowMillis) {
        Entry entry = new Entry();
        entry.lastSeenMillis = nowMillis;
        entries.put(sessionId, entry);
    }

    public synchronized void sessionEnded(String sessionId) {
        entries.remove(sessionId);
    }

    /** Records one heartbeat and returns the updated counters. */
    public synchronized Stats record(String sessionId, long seq, long nowMillis) {
        Entry entry = entries.computeIfAbsent(sessionId, id -> new Entry());
        entry.lastSeenMillis = nowMillis;
        if (entry.highest < 0) {
            entry.highest = seq;
            entry.received++;
        } else if (seq > entry.highest) {
            long gap = seq - entry.highest - 1; // datagrams that should have arrived in between
            for (long missing = entry.highest + 1; missing < seq && entry.gaps.size() < MAX_REMEMBERED_GAPS; missing++) entry.gaps.add(missing);
            entry.missed += gap;
            entry.highest = seq;
            entry.received++;
        } else if (entry.gaps.remove(seq)) {
            entry.missed--;       // it was not lost after all...
            entry.outOfOrder++;   // ...it just arrived late
            entry.received++;
        } else {
            entry.duplicates++;
        }
        return snapshot(entry);
    }

    /** A heartbeat without a numeric sequence number only refreshes presence. */
    public synchronized void touch(String sessionId, long nowMillis) {
        entries.computeIfAbsent(sessionId, id -> new Entry()).lastSeenMillis = nowMillis;
    }

    public synchronized boolean isAway(String sessionId, long nowMillis) {
        Entry entry = entries.get(sessionId);
        return entry != null && nowMillis - entry.lastSeenMillis > awayAfterMillis;
    }

    public synchronized Stats stats(String sessionId) {
        Entry entry = entries.get(sessionId);
        return entry == null ? new Stats(0, 0, 0, 0, -1) : snapshot(entry);
    }

    private static Stats snapshot(Entry entry) {
        return new Stats(entry.received, entry.missed, entry.outOfOrder, entry.duplicates, entry.highest);
    }
}
