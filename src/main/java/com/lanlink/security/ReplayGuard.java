package com.lanlink.security;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Replay protection for LOGIN frames.
 * Each LOGIN carries a random nonce and the client's timestamp. A login is refused when
 *  - its timestamp is more than the window (120 s) old or in the future, or
 *  - its nonce was already used inside the window.
 * Nonces only need to be remembered for the window: an older copy fails the timestamp check.
 *
 * TLS already stops an eavesdropper from replaying encrypted records; this guard stops an
 * application-level replay of a captured LOGIN frame (for example by a logging proxy or a
 * compromised client) and demonstrates the nonce + timestamp technique.
 */
public final class ReplayGuard {
    public enum Verdict { ACCEPTED, REPLAYED_NONCE, STALE_TIMESTAMP, FUTURE_TIMESTAMP, MALFORMED }

    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{16,64}");
    private final long windowMillis;
    private final Map<String, Long> seen = new HashMap<>(); // nonce -> its timestamp

    public ReplayGuard(Duration window) {
        this.windowMillis = window.toMillis();
    }

    public synchronized Verdict check(String nonce, long timestampMillis, long nowMillis) {
        if (nonce == null || !NONCE.matcher(nonce).matches()) return Verdict.MALFORMED;
        if (nowMillis - timestampMillis > windowMillis) return Verdict.STALE_TIMESTAMP;
        if (timestampMillis - nowMillis > windowMillis) return Verdict.FUTURE_TIMESTAMP;
        seen.values().removeIf(stamp -> nowMillis - stamp > windowMillis); // forget nonces that can no longer pass
        if (seen.putIfAbsent(nonce, timestampMillis) != null) return Verdict.REPLAYED_NONCE;
        return Verdict.ACCEPTED;
    }

    public long windowSeconds() {
        return windowMillis / 1000;
    }
}
