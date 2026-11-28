package com.lanlink.udp;

import com.lanlink.server.Log;
import com.lanlink.server.Sessions;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;

/**
 * UDP service on chat port + 1. Answers HEARTBEAT with HEARTBEAT_ACK and PING with PONG.
 * Every datagram must name a live chat session and come from that session's IP address.
 */
public final class UdpHeartbeatServer {
    private final DatagramSocket socket;
    private final Thread thread;

    private UdpHeartbeatServer(DatagramSocket socket) {
        this.socket = socket;
        this.thread = new Thread(this::loop, "synq-udp-heartbeat");
        this.thread.setDaemon(true);
    }

    /** Binds the UDP port and starts the receive loop on its own thread. */
    public static UdpHeartbeatServer start(InetAddress bindAddress, int port) throws SocketException {
        DatagramSocket socket = new DatagramSocket(new InetSocketAddress(bindAddress, port));
        UdpHeartbeatServer server = new UdpHeartbeatServer(socket);
        server.thread.start();
        return server;
    }

    public void close() {
        socket.close();
    }

    private void loop() {
        byte[] buffer = new byte[512];
        while (!socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet); // blocks until one datagram arrives; UDP keeps message boundaries
                String value = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
                String response = respond(value.split("\\t", -1), packet);
                if (response != null) {
                    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                    // Reply to the exact address/port the request came from (no connection in UDP).
                    socket.send(new DatagramPacket(bytes, bytes.length, packet.getAddress(), packet.getPort()));
                }
            } catch (IOException ex) {
                if (!socket.isClosed()) Log.warn("UDP: " + ex.getMessage());
            }
        }
    }

    private String respond(String[] fields, DatagramPacket packet) {
        if (fields.length == 3 && fields[0].equals("HEARTBEAT") && Sessions.validUdpSource(fields[1], packet.getAddress())) {
            Log.event("udp", "UDP HEARTBEAT id=" + fields[2] + " session=" + fields[1] + " endpoint=" + packet.getSocketAddress());
            return "HEARTBEAT_ACK\t" + fields[2];
        }
        if (fields.length == 3 && fields[0].equals("PING") && Sessions.validUdpSource(fields[2], packet.getAddress())) {
            Log.event("udp", "UDP PING id=" + fields[1] + " endpoint=" + packet.getSocketAddress());
            return "PONG\t" + fields[1];
        }
        return null;
    }
}
