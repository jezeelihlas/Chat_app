package com.lanlink.security;

import java.net.InetAddress;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * M5 demo: proves a captured LOGIN frame cannot be used twice.
 * Registers a throwaway account, logs in once, resends the identical frame, then tries an old timestamp.
 * Usage: replay-demo [host] [authPort]
 */
public final class ReplayDemo {
    private ReplayDemo() { }

    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 5443;
        AuthClient client = new AuthClient(TlsContexts.clientFromSettings(), host, InetAddress.getByName(host), port);
        SecureRandom random = new SecureRandom();
        byte[] suffix = new byte[2];
        random.nextBytes(suffix);
        byte[] secret = new byte[12];
        random.nextBytes(secret);
        String user = "replay-" + HexFormat.of().formatHex(suffix);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);

        client.register(user, password);
        System.out.println("1. Registered throwaway account '" + user + "' over TLS " + host + ":" + port);

        String frame = AuthClient.loginFrame(user, password, AuthClient.newNonce(), System.currentTimeMillis());
        String[] parts = frame.split("\t");
        System.out.println("2. LOGIN nonce=" + parts[3] + " timestamp=" + parts[4]);
        AuthClient.Login login = client.send(frame);
        System.out.println("   ACCEPTED: token " + login.token().substring(0, 8) + "... role=" + login.role());

        System.out.println("3. Replaying the identical LOGIN frame (same nonce and timestamp)");
        attempt(client, frame);

        long old = System.currentTimeMillis() - 180_000;
        System.out.println("4. LOGIN with a fresh nonce but a timestamp 180 s old");
        attempt(client, AuthClient.loginFrame(user, password, AuthClient.newNonce(), old));

        System.out.println("Check the server console for the 'replay rejected' lines.");
    }

    private static void attempt(AuthClient client, String frame) throws Exception {
        try {
            client.send(frame);
            System.out.println("   UNEXPECTED: the server accepted it");
        } catch (AuthClient.AuthException rejected) {
            System.out.println("   REJECTED: " + rejected.getMessage());
        }
    }
}
