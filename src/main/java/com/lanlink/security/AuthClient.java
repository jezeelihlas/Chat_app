package com.lanlink.security;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.util.Base64;

/** Client side of the TLS login service: one TLS connection per REGISTER or LOGIN request. */
public final class AuthClient {
    public record Login(String token, long expiresAtMillis, Role role, String username) { }

    /** The auth service refused the request (wrong password, replay, taken username...). */
    public static final class AuthException extends IOException {
        public AuthException(String message) { super(message); }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TIMEOUT_MILLIS = 5000;

    private final SSLContext context;
    private final String host;
    private final InetAddress address;
    private final int port;

    /** @param host the name used for certificate hostname verification; address is where to connect */
    public AuthClient(SSLContext context, String host, InetAddress address, int port) {
        this.context = context;
        this.host = host;
        this.address = address;
        this.port = port;
    }

    public int port() {
        return port;
    }

    public void register(String username, String password) throws IOException {
        String[] reply = exchange(Frames.REGISTER + "\t" + Protocol.enc(username) + "\t" + Protocol.enc(password));
        if (!reply[0].equals(Frames.REGISTERED)) throw failure(reply);
    }

    /** Logs in with a fresh random nonce and the current time (replay protection). */
    public Login login(String username, String password) throws IOException {
        return send(loginFrame(username, password, newNonce(), System.currentTimeMillis()));
    }

    /** Sends a prepared LOGIN frame exactly as given; used by the replay demo to resend a captured frame. */
    public Login send(String loginFrame) throws IOException {
        String[] reply = exchange(loginFrame);
        if (!reply[0].equals(Frames.LOGIN_OK) || reply.length < 5) throw failure(reply);
        return new Login(reply[1], Long.parseLong(reply[2]), Role.valueOf(reply[3]), Protocol.dec(reply[4]));
    }

    public static String loginFrame(String username, String password, String nonce, long timestampMillis) {
        return Frames.LOGIN + "\t" + Protocol.enc(username) + "\t" + Protocol.enc(password) + "\t" + nonce + "\t" + timestampMillis;
    }

    /** 16 random bytes, Base64URL: used once per LOGIN. */
    public static String newNonce() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String[] exchange(String frame) throws IOException {
        try (SSLSocket socket = TlsContexts.connect(context, host, address, port, TIMEOUT_MILLIS)) {
            OutputStream out = socket.getOutputStream();
            out.write(Protocol.frame(frame)); // encrypted by the TLS record layer
            out.flush();
            return Protocol.fields(Protocol.read(new DataInputStream(socket.getInputStream())));
        }
    }

    private static AuthException failure(String[] reply) {
        if (reply[0].equals(Frames.AUTH_ERROR) && reply.length > 1) return new AuthException(Protocol.dec(reply[1]));
        return new AuthException("Unexpected reply from the login service: " + reply[0]);
    }
}
