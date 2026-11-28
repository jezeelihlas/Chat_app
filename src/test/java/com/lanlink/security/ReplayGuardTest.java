package com.lanlink.security;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.lanlink.security.ReplayGuard.Verdict.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** M5: nonce + timestamp replay protection with a 120 s window. */
class ReplayGuardTest {
    private final ReplayGuard guard = new ReplayGuard(Duration.ofSeconds(120));
    private final long now = 1_800_000_000_000L;

    @Test void aNonceIsAcceptedOnceAndRejectedWhenReplayed() {
        String nonce = AuthClient.newNonce();
        assertEquals(ACCEPTED, guard.check(nonce, now, now));
        assertEquals(REPLAYED_NONCE, guard.check(nonce, now, now + 5_000));
        assertEquals(ACCEPTED, guard.check(AuthClient.newNonce(), now, now + 5_000), "a fresh nonce is fine");
    }

    @Test void timestampsOutsideTheWindowAreRejected() {
        assertEquals(ACCEPTED, guard.check(AuthClient.newNonce(), now - 119_000, now));
        assertEquals(STALE_TIMESTAMP, guard.check(AuthClient.newNonce(), now - 121_000, now));
        assertEquals(FUTURE_TIMESTAMP, guard.check(AuthClient.newNonce(), now + 121_000, now));
    }

    @Test void aReplayAfterTheWindowFailsOnItsOldTimestamp() {
        String nonce = AuthClient.newNonce();
        assertEquals(ACCEPTED, guard.check(nonce, now, now));
        assertEquals(STALE_TIMESTAMP, guard.check(nonce, now, now + 200_000), "nonce forgotten, but the timestamp is now too old");
    }

    @Test void malformedNoncesAreRejected() {
        assertEquals(MALFORMED, guard.check("short", now, now));
        assertEquals(MALFORMED, guard.check("has spaces in it!!!!!", now, now));
        assertEquals(MALFORMED, guard.check(null, now, now));
    }
}
