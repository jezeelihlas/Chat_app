package com.lanlink.udp;

import com.lanlink.security.Role;
import com.lanlink.security.TokenStore;
import com.lanlink.server.ChatServer;
import com.lanlink.support.TestChatClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** M2 over real sockets: heartbeat sequence gaps reported in HEARTBEAT_ACK, and multicast announce/notice delivery. */
class UdpMulticastIntegrationTest {
    @Test void heartbeatAckCarriesTheServersLossCounters() throws Exception {
        int port = TestChatClient.freeTcpUdpPair();
        Thread server = new Thread(() -> { try { ChatServer.start("nio", "127.0.0.1", port); } catch (Exception ex) { ex.printStackTrace(); } }, "udp-seq-test");
        server.setDaemon(true);
        server.start();
        try (TestChatClient client = TestChatClient.connectWhenReady(port); DatagramSocket udp = new DatagramSocket()) {
            String session = client.join("rasini", TokenStore.shared().issue("rasini", Role.USER, InetAddress.getLoopbackAddress()).token());
            udp.setSoTimeout(1500);
            InetAddress loopback = InetAddress.getByName("127.0.0.1");
            assertEquals("HEARTBEAT_ACK\t1\t1\t0\t0", exchange(udp, "HEARTBEAT\t" + session + "\t1", loopback, port + 1));
            assertEquals("HEARTBEAT_ACK\t2\t2\t0\t0", exchange(udp, "HEARTBEAT\t" + session + "\t2", loopback, port + 1));
            // seq 3 and 4 are "lost": the server only learns about it from the jump to 5
            assertEquals("HEARTBEAT_ACK\t5\t3\t2\t0", exchange(udp, "HEARTBEAT\t" + session + "\t5", loopback, port + 1));
            assertEquals("HEARTBEAT_ACK\t3\t4\t1\t1", exchange(udp, "HEARTBEAT\t" + session + "\t3", loopback, port + 1), "late arrival");
            // A heartbeat for someone else's session from this address is ignored (no reply).
            udp.setSoTimeout(300);
            sendUdp(udp, "HEARTBEAT\tnot-a-session\t1", loopback, port + 1);
            assertThrows(java.net.SocketTimeoutException.class, () -> receive(udp));
        } finally {
            ChatServer.stop(port);
            server.join(2000);
        }
    }

    @Test void announcementsAndNoticesReachAGroupMember() throws Exception {
        int groupPort = 40000 + ThreadLocalRandom.current().nextInt(20000);
        InetSocketAddress group = new InetSocketAddress("230.0.0.50", groupPort);
        BlockingQueue<Announcement> servers = new ArrayBlockingQueue<>(64);
        BlockingQueue<LanNotice> notices = new ArrayBlockingQueue<>(8);
        try (DiscoveryListener listener = DiscoveryListener.start(group, servers::offer, notices::offer);
             MulticastAnnouncer announcer = MulticastAnnouncer.start(group, "Test server", 5443, 5000, 5002)) {
            Announcement heard = servers.poll(6, TimeUnit.SECONDS);
            Assumptions.assumeTrue(heard != null, "multicast is not delivered on this machine (no interface / blocked)");
            assertEquals("Test server", heard.serverName());
            assertEquals(5000, heard.chatPort());
            announcer.announce("admin", "Lab closes at 5 pm");
            LanNotice notice = notices.poll(4, TimeUnit.SECONDS);
            assertNotNull(notice);
            assertEquals("Lab closes at 5 pm", notice.text());
            assertNull(notices.poll(800, TimeUnit.MILLISECONDS), "the repeated copy of the same notice is dropped by the listener");
        }
    }

    private static String exchange(DatagramSocket udp, String frame, InetAddress address, int port) throws Exception {
        sendUdp(udp, frame, address, port);
        return receive(udp);
    }

    private static void sendUdp(DatagramSocket udp, String frame, InetAddress address, int port) throws Exception {
        byte[] data = frame.getBytes(StandardCharsets.UTF_8);
        udp.send(new DatagramPacket(data, data.length, address, port));
    }

    private static String receive(DatagramSocket udp) throws Exception {
        byte[] buffer = new byte[512];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        udp.receive(packet);
        return new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
    }
}
