package com.lanlink.udp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** M2: missed / out-of-order / duplicate heartbeats from sequence numbers, and away detection. */
class HeartbeatMonitorTest {
    @Test void countsGapsLateArrivalsAndDuplicates() {
        HeartbeatMonitor monitor = new HeartbeatMonitor(10_000);
        monitor.record("s", 1, 0);
        monitor.record("s", 2, 0);
        HeartbeatMonitor.Stats afterGap = monitor.record("s", 5, 0); // 3 and 4 never arrived (yet)
        assertEquals(3, afterGap.received());
        assertEquals(2, afterGap.missed());
        assertEquals(40.0, afterGap.lossPercent(), 0.001);

        HeartbeatMonitor.Stats late = monitor.record("s", 3, 0); // 3 shows up after 5
        assertEquals(1, late.missed());
        assertEquals(1, late.outOfOrder());
        assertEquals(4, late.received());

        HeartbeatMonitor.Stats dup = monitor.record("s", 3, 0);
        assertEquals(1, dup.duplicates());
        assertEquals(1, dup.missed(), "a duplicate changes nothing else");
        assertEquals(6, monitor.record("s", 6, 0).highestSeq());
    }

    @Test void sessionsAreIndependent() {
        HeartbeatMonitor monitor = new HeartbeatMonitor(10_000);
        monitor.record("a", 1, 0);
        monitor.record("b", 10, 0); // first heartbeat of b: no gap, whatever its number
        assertEquals(0, monitor.record("b", 11, 0).missed());
        assertEquals(1, monitor.record("a", 3, 0).missed());
    }

    @Test void awayAfterTheTimeoutAndBackOnTheNextHeartbeat() {
        HeartbeatMonitor monitor = new HeartbeatMonitor(10_000);
        monitor.sessionStarted("s", 0);
        assertFalse(monitor.isAway("s", 9_000), "grace period after joining");
        assertTrue(monitor.isAway("s", 10_001));
        monitor.record("s", 1, 10_500);
        assertFalse(monitor.isAway("s", 12_000));
        monitor.sessionEnded("s");
        assertFalse(monitor.isAway("s", 99_000), "unknown sessions are not reported");
    }
}
