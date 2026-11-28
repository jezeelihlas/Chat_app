package com.lanlink.udp;

import com.lanlink.server.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Server side of multicast (M2). Every 2 s it sends an ANNOUNCE datagram to the group
 * (default 230.0.0.50:5003) on every active IPv4 interface, and on request it sends admin
 * LAN_NOTICE announcements. One datagram to the group reaches every member: the sender does
 * not need to know who is listening.
 */
public final class MulticastAnnouncer implements AutoCloseable {
    public static final String DEFAULT_GROUP = "230.0.0.50";
    public static final int DEFAULT_PORT = 5003;
    private static final long ANNOUNCE_EVERY_SECONDS = 2;

    private record Route(NetworkInterface networkInterface, String ipv4) { }

    private final MulticastSocket socket;
    private final InetSocketAddress group;
    private final String serverName;
    private final int authPort, chatPort, filePort;
    private final ScheduledExecutorService timer;
    private final Set<String> failingInterfaces = Collections.synchronizedSet(new HashSet<>());

    private MulticastAnnouncer(MulticastSocket socket, InetSocketAddress group, String serverName, int authPort, int chatPort, int filePort) {
        this.socket = socket;
        this.group = group;
        this.serverName = serverName;
        this.authPort = authPort;
        this.chatPort = chatPort;
        this.filePort = filePort;
        this.timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "synq-multicast");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** -Dsynq.multicast=230.0.0.50:5003 overrides the group. */
    public static InetSocketAddress groupFromSettings() {
        String value = System.getProperty("synq.multicast", DEFAULT_GROUP + ":" + DEFAULT_PORT);
        int colon = value.lastIndexOf(':');
        return new InetSocketAddress(value.substring(0, colon), Integer.parseInt(value.substring(colon + 1)));
    }

    public static MulticastAnnouncer start(InetSocketAddress group, String serverName, int authPort, int chatPort, int filePort) throws IOException {
        MulticastSocket socket = new MulticastSocket(); // any free local port: this socket only sends
        socket.setTimeToLive(1); // TTL 1: routers drop it, so announcements never leave the local network
        MulticastAnnouncer announcer = new MulticastAnnouncer(socket, group, serverName, authPort, chatPort, filePort);
        announcer.timer.scheduleAtFixedRate(announcer::announceServer, 0, ANNOUNCE_EVERY_SECONDS, TimeUnit.SECONDS);
        return announcer;
    }

    public InetSocketAddress group() {
        return group;
    }

    /** Queues an admin announcement; sent twice, 300 ms apart, because UDP may drop one copy. */
    public void announce(String from, String text) {
        LanNotice notice = new LanNotice(UUID.randomUUID().toString().substring(0, 12), from, text, System.currentTimeMillis());
        Runnable send = () -> {
            for (Route route : routes()) send(route, notice.toFrame());
        };
        timer.execute(send);
        timer.schedule(send, 300, TimeUnit.MILLISECONDS);
        Log.info("MULTICAST LAN_NOTICE id=" + notice.id() + " from=" + from + " group=" + group.getAddress().getHostAddress() + ":" + group.getPort());
    }

    private void announceServer() {
        for (Route route : routes()) {
            send(route, new Announcement(serverName, route.ipv4(), authPort, chatPort, filePort).toFrame());
        }
    }

    private void send(Route route, String frame) {
        byte[] data = frame.getBytes(StandardCharsets.UTF_8);
        try {
            synchronized (socket) {
                socket.setNetworkInterface(route.networkInterface()); // choose the outgoing interface (IP_MULTICAST_IF)
                socket.send(new DatagramPacket(data, data.length, group));
            }
            failingInterfaces.remove(route.networkInterface().getName());
        } catch (IOException ex) {
            if (failingInterfaces.add(route.networkInterface().getName())) {
                Log.warn("Multicast send failed on " + route.networkInterface().getDisplayName() + ": " + ex.getMessage());
            }
        }
    }

    /** Every interface that is up, supports multicast and has an IPv4 address (re-read each time: Wi-Fi may connect later). */
    static List<Route> routes() {
        List<Route> routes = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || !nif.supportsMulticast() || isVirtualMachineAdapter(nif)) continue;
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (address instanceof Inet4Address) {
                        routes.add(new Route(nif, address.getHostAddress()));
                        break;
                    }
                }
            }
        } catch (SocketException ex) {
            Log.warn("Cannot list network interfaces: " + ex.getMessage());
        }
        return routes;
    }

    /** VirtualBox / VMware / Hyper-V / WSL adapters only reach local VMs; announcing on them just confuses the server list. */
    private static boolean isVirtualMachineAdapter(NetworkInterface nif) {
        String name = (nif.getDisplayName() + " " + nif.getName()).toLowerCase(java.util.Locale.ROOT);
        return name.contains("virtualbox") || name.contains("vmware") || name.contains("hyper-v") || name.contains("vethernet") || name.contains("wsl");
    }

    @Override public void close() {
        timer.shutdownNow();
        socket.close();
    }
}
