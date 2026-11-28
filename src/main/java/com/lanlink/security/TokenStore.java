package com.lanlink.security;

import java.net.InetAddress;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Session tokens issued by the TLS auth service and checked by the chat and file services.
 *
 * A token is 32 SecureRandom bytes (Base64URL), expires after a TTL (2 h by default), and is
 * bound to the IP address that logged in. The chat port (5000) is plaintext, so a token seen
 * on the wire cannot be reused from another machine; full encryption needs `server tls`.
 */
public final class TokenStore {
    public static final Duration DEFAULT_TTL = Duration.ofHours(2);
    private static final TokenStore SHARED = new TokenStore(DEFAULT_TTL);

    public record Grant(String token, String username, Role role, InetAddress boundAddress, long expiresAtMillis) { }

    /** Validation outcome: either a grant or the reason it was refused. */
    public record Result(Grant grant, String problem) {
        public boolean ok() { return grant != null; }
        static Result refused(String problem) { return new Result(null, problem); }
    }

    private final Map<String, Grant> grants = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Duration ttl;

    public TokenStore(Duration ttl) {
        this.ttl = ttl;
    }

    /** The store shared by the services of one server process. */
    public static TokenStore shared() {
        return SHARED;
    }

    public Grant issue(String username, Role role, InetAddress clientAddress) {
        return issue(username, role, clientAddress, ttl);
    }

    public Grant issue(String username, Role role, InetAddress clientAddress, Duration lifetime) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes); // 256 unpredictable bits
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Grant grant = new Grant(token, username, role, clientAddress, System.currentTimeMillis() + lifetime.toMillis());
        grants.put(token, grant);
        purgeExpired();
        return grant;
    }

    public Result validate(String token, InetAddress from) {
        Grant grant = token == null ? null : grants.get(token);
        if (grant == null) return Result.refused("unknown session token");
        if (System.currentTimeMillis() > grant.expiresAtMillis()) {
            grants.remove(token);
            return Result.refused("session token expired, log in again");
        }
        if (!sameHost(grant.boundAddress(), from)) return Result.refused("session token was issued to a different IP address");
        return new Result(grant, null);
    }

    private static boolean sameHost(InetAddress bound, InetAddress from) {
        if (bound == null || from == null) return false;
        return bound.equals(from) || bound.isLoopbackAddress() && from.isLoopbackAddress();
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        grants.values().removeIf(grant -> grant.expiresAtMillis() < now);
    }
}
