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
    private final HeartbeatMonitor monitor = HeartbeatMonitor.shared();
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
            long now = System.currentTimeMillis();
            Long seq = sequenceNumber(fields[2]);
            if (seq == null) { // older clients/tests send a free-form id: presence only, original 2-field reply
                monitor.touch(fields[1], now);
                Log.event("udp", "UDP HEARTBEAT id=" + fields[2] + " session=" + fields[1] + " endpoint=" + packet.getSocketAddress());
                return "HEARTBEAT_ACK\t" + fields[2];
            }
            long missedBefore = monitor.stats(fields[1]).missed();
            HeartbeatMonitor.Stats stats = monitor.record(fields[1], seq, now);
            String name = Sessions.find(fields[1]).map(Sessions.Session::displayName).orElse("?");
            if (stats.missed() > missedBefore) {
                // M2: a jump in the sequence number = datagrams that never arrived
                Log.info(String.format("UDP LOSS user=%s seq=%d: %d heartbeat(s) missing  [received=%d missed=%d outOfOrder=%d loss=%.1f%%]",
                        name, seq, stats.missed() - missedBefore, stats.received(), stats.missed(), stats.outOfOrder(), stats.lossPercent()));
            } else {
                Log.event("udp", String.format("UDP HEARTBEAT user=%s seq=%d received=%d missed=%d outOfOrder=%d loss=%.1f%% endpoint=%s",
                        name, seq, stats.received(), stats.missed(), stats.outOfOrder(), stats.lossPercent(), packet.getSocketAddress()));
            }
            return "HEARTBEAT_ACK\t" + seq + "\t" + stats.received() + "\t" + stats.missed() + "\t" + stats.outOfOrder();
        }
        if (fields.length == 3 && fields[0].equals("PING") && Sessions.validUdpSource(fields[2], packet.getAddress())) {
            Log.event("udp", "UDP PING id=" + fields[1] + " endpoint=" + packet.getSocketAddress());
            return "PONG\t" + fields[1];
        }
        return null;
    }

    private static Long sequenceNumber(String value) {
        if (value.isEmpty() || value.length() > 18) return null;
        for (int i = 0; i < value.length(); i++) if (!Character.isDigit(value.charAt(i))) return null;
        return Long.parseLong(value);
    }
}
