package com.lanlink.tcp;

import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.*;

/** M1: socket exceptions become messages a user can act on. */
class ConnectionErrorsTest {
    @Test void refusedConnectionFromARealSocketNamesTheEndpoint() throws Exception {
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) { closedPort = probe.getLocalPort(); } // now nothing listens there
        Exception error = assertThrows(ConnectException.class, () -> {
            try (Socket socket = new Socket()) { socket.connect(new InetSocketAddress("127.0.0.1", closedPort), 2000); }
        });
        assertTrue(ConnectionErrors.describe(error, "127.0.0.1", closedPort).startsWith("Nothing is listening on 127.0.0.1:" + closedPort));
    }

    @Test void mapsTheCommonFailures() {
        assertTrue(ConnectionErrors.describe(new UnknownHostException("no-such-host"), "no-such-host", 5000).startsWith("Cannot find the server \"no-such-host\""));
        assertTrue(ConnectionErrors.describe(new SocketTimeoutException("Connect timed out"), "10.0.0.9", 5000).startsWith("Timed out connecting to 10.0.0.9:5000"));
        assertTrue(ConnectionErrors.describe(new SocketTimeoutException("Read timed out"), "10.0.0.9", 5000).contains("stopped answering"));
        assertTrue(ConnectionErrors.describe(new java.io.EOFException(), "h", 1).contains("closed the connection"));
        assertTrue(ConnectionErrors.describe(new java.net.SocketException("Connection reset"), "h", 1).contains("was reset"));
        assertTrue(ConnectionErrors.describe(new ExecutionException(new ConnectException("Connection refused")), "h", 5000).startsWith("Nothing is listening on h:5000"),
                "wrapped causes from SwingWorker.get() are unwrapped");
    }
}
