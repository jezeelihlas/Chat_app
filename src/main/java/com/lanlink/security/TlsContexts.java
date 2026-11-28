package com.lanlink.security;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Builds the TLS contexts used by the auth service (5443), the `server tls` chat mode and the client.
 * Server: PKCS12 key store -> KeyManagerFactory -> SSLContext (proves the server's identity).
 * Client: PKCS12 trust store -> TrustManagerFactory -> SSLContext, plus hostname verification.
 */
public final class TlsContexts {
    private TlsContexts() { }

    /** Server context from -Dlanlink.keystore (default server.p12) and SYNQ_TLS_STOREPASS / -Dlanlink.storepass. */
    public static SSLContext serverFromSettings() throws GeneralSecurityException, IOException {
        String store = System.getProperty("lanlink.keystore", "server.p12");
        String password = System.getProperty("lanlink.storepass", System.getenv("SYNQ_TLS_STOREPASS"));
        if (password == null) {
            throw new IllegalArgumentException("TLS needs the server key store: set SYNQ_TLS_STOREPASS (or -Dlanlink.storepass) and provide "
                    + store + " (run scripts/generate-dev-certificates.ps1)");
        }
        return server(store, password.toCharArray());
    }

    public static SSLContext server(String keyStorePath, char[] password) throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keyStorePath)) { keys.load(in, password); }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password); // private key + certificate chain presented during the handshake
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, new SecureRandom());
        return context;
    }

    /** Client context from -Dlanlink.truststore (default client-truststore.p12) and SYNQ_TLS_TRUSTPASS / -Dlanlink.trustpass. */
    public static SSLContext clientFromSettings() throws GeneralSecurityException, IOException {
        String store = System.getProperty("lanlink.truststore", "client-truststore.p12");
        String password = System.getProperty("lanlink.trustpass", System.getenv("SYNQ_TLS_TRUSTPASS"));
        if (password == null) {
            throw new IOException("TLS login needs the client trust store: set SYNQ_TLS_TRUSTPASS (or -Dlanlink.trustpass) and provide " + store);
        }
        return client(store, password.toCharArray());
    }

    public static SSLContext client(String trustStorePath, char[] password) throws GeneralSecurityException, IOException {
        KeyStore trusted = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(trustStorePath)) { trusted.load(in, password); }
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trusted); // only certificates in this store are accepted
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers.getTrustManagers(), new SecureRandom());
        return context;
    }

    /** TLS 1.3 and 1.2 only. */
    public static String[] modernProtocols(String[] supported) {
        return Arrays.stream(supported).filter(p -> p.equals("TLSv1.3") || p.equals("TLSv1.2")).toArray(String[]::new);
    }

    /**
     * Opens TCP with a connect timeout, then layers TLS on top and completes the handshake.
     * Hostname verification ("HTTPS" algorithm) rejects a trusted certificate issued for a different host.
     */
    public static SSLSocket connect(SSLContext context, String host, InetAddress address, int port, int timeoutMillis) throws IOException {
        Socket transport = new Socket();
        transport.connect(new InetSocketAddress(address, port), timeoutMillis);
        SSLSocket ssl = (SSLSocket) context.getSocketFactory().createSocket(transport, host, port, true);
        SSLParameters parameters = ssl.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS"); // certificate SAN must match host
        parameters.setProtocols(modernProtocols(ssl.getSupportedProtocols()));
        ssl.setSSLParameters(parameters);
        ssl.setSoTimeout(timeoutMillis * 2);
        ssl.startHandshake();
        return ssl;
    }
}
