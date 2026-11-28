package com.lanlink.udp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Client side of multicast (M2): joins the group, receives server ANNOUNCE datagrams (for the
 * "Servers on this LAN" list) and admin LAN_NOTICE announcements (for the banner).
 */
public final class DiscoveryListener implements AutoCloseable {
    private final MulticastSocket socket;
    private final Set<String> seenNotices = new LinkedHashSet<>();

    private DiscoveryListener(MulticastSocket socket) {
        this.socket = socket;
    }

    public static DiscoveryListener start(InetSocketAddress group, Consumer<Announcement> onServer, Consumer<LanNotice> onNotice) throws IOException {
        // SO_REUSEADDR is enabled by MulticastSocket, so several clients on one computer can all listen on 5003.
        MulticastSocket socket = new MulticastSocket(group.getPort());
        int joined = 0;
        for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nif.isUp() || !nif.supportsMulticast() || !hasIpv4(nif)) continue;
            try {
                socket.joinGroup(group, nif); // IGMP join: ask this network to deliver the group's datagrams here
                joined++;
            } catch (IOException ignored) {
                // some virtual adapters refuse; the others still work
            }
        }
        if (joined == 0) socket.joinGroup(group, null); // fall back to the system default interface
        DiscoveryListener listener = new DiscoveryListener(socket);
        Thread thread = new Thread(() -> listener.receiveLoop(onServer, onNotice), "synq-discovery");
        thread.setDaemon(true);
        thread.start();
        return listener;
    }

    private void receiveLoop(Consumer<Announcement> onServer, Consumer<LanNotice> onNotice) {
        byte[] buffer = new byte[2048];
        while (!socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                String frame = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
                Announcement.parse(frame).ifPresent(onServer);
                LanNotice.parse(frame).ifPresent(notice -> {
                    if (firstTime(notice.id())) onNotice.accept(notice); // the server sends each notice twice
                });
            } catch (IOException ex) {
                if (socket.isClosed()) return;
            }
        }
    }

    private synchronized boolean firstTime(String noticeId) {
        boolean added = seenNotices.add(noticeId);
        if (seenNotices.size() > 200) seenNotices.remove(seenNotices.iterator().next());
        return added;
    }

    private static boolean hasIpv4(NetworkInterface nif) {
        for (InetAddress address : Collections.list(nif.getInetAddresses())) if (address instanceof Inet4Address) return true;
        return false;
    }

    @Override public void close() {
        socket.close();
    }
}
