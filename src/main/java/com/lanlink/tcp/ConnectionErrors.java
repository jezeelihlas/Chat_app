package com.lanlink.tcp;

import javax.net.ssl.SSLException;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.concurrent.ExecutionException;

/** Turns low-level socket exceptions into messages a user can act on. */
public final class ConnectionErrors {
    private ConnectionErrors() { }

    public static String describe(Throwable error, String host, int port) {
        Throwable e = unwrap(error);
        String where = host + ":" + port;
        String message = e.getMessage() == null ? "" : e.getMessage();
        String lower = message.toLowerCase(Locale.ROOT);
        if (e instanceof UnknownHostException) {
            // DNS / hosts lookup failed inside InetAddress.getByName
            return "Cannot find the server \"" + host + "\". Check the address, or use the IP address shown by ipconfig on the server laptop.";
        }
        if (e instanceof SocketTimeoutException) {
            if (lower.contains("connect")) {
                return "Timed out connecting to " + where + ". Check that both devices are on the same network and that the firewall allows this port.";
            }
            return "The server at " + where + " stopped answering (read timed out). The connection was closed.";
        }
        if (e instanceof ConnectException) {
            if (lower.contains("timed out")) return "Timed out connecting to " + where + ". Check the network and the firewall.";
            // RST from the remote host: the machine is reachable but no process listens on that port
            return "Nothing is listening on " + where + ". Start the SYNQ server, or check the address and port.";
        }
        if (e instanceof NoRouteToHostException) {
            return "No network route to " + host + ". Check that both devices are on the same Wi-Fi or hotspot.";
        }
        if (e instanceof SSLException) {
            return "Secure (TLS) connection to " + where + " failed: the server certificate is not trusted or does not match this address. "
                    + "Check client-truststore.p12 and the certificate SAN. (" + message + ")";
        }
        if (e instanceof EOFException) {
            return "The server at " + where + " closed the connection.";
        }
        if (e instanceof SocketException && (lower.contains("reset") || lower.contains("abort"))) {
            return "The connection to " + where + " was reset: the server stopped or the network dropped.";
        }
        if (e instanceof IOException) {
            return "Network error with " + where + ": " + (message.isEmpty() ? e.getClass().getSimpleName() : message);
        }
        return message.isEmpty() ? e.getClass().getSimpleName() : message;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof ExecutionException || current instanceof RuntimeException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
