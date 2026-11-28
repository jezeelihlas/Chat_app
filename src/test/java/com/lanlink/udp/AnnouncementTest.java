package com.lanlink.udp;

import com.lanlink.protocol.Protocol;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** M2: multicast frames are parsed strictly because anyone on the LAN can send to the group. */
class AnnouncementTest {
    @Test void announcementRoundTrips() {
        Announcement original = new Announcement("SYNQ on LAB-PC 07", "192.168.137.1", 5443, 5000, 5002);
        String frame = original.toFrame();
        assertTrue(frame.startsWith("ANNOUNCE\t"));
        assertEquals(Optional.of(original), Announcement.parse(frame));
    }

    @Test void rejectsMalformedAnnouncements() {
        String name = Protocol.enc("SYNQ");
        assertTrue(Announcement.parse("ANNOUNCE\t" + name + "\tevil.example.com\t5443\t5000\t5002").isEmpty(), "host names are never resolved");
        assertTrue(Announcement.parse("ANNOUNCE\t" + name + "\t300.1.1.1\t5443\t5000\t5002").isEmpty());
        assertTrue(Announcement.parse("ANNOUNCE\t" + name + "\t10.0.0.5\t0\t5000\t5002").isEmpty(), "port 0");
        assertTrue(Announcement.parse("ANNOUNCE\t" + name + "\t10.0.0.5\t5443\t70000\t5002").isEmpty(), "port > 65535");
        assertTrue(Announcement.parse("ANNOUNCE\t" + name + "\t10.0.0.5\t5443\t5000").isEmpty(), "missing field");
        assertTrue(Announcement.parse("ANNOUNCE\t%%%\t10.0.0.5\t5443\t5000\t5002").isEmpty(), "bad Base64");
        assertTrue(Announcement.parse("HELLO\t" + name + "\t10.0.0.5\t5443\t5000\t5002").isEmpty());
    }

    @Test void lanNoticeRoundTripsAndRejectsJunk() {
        LanNotice notice = new LanNotice("a1b2c3d4e5f6", "admin", "Lab closes at 5 pm", 1_800_000_000_000L);
        assertEquals(Optional.of(notice), LanNotice.parse(notice.toFrame()));
        assertTrue(LanNotice.parse("LAN_NOTICE\tid with space\t" + Protocol.enc("a") + "\t" + Protocol.enc("b") + "\t1").isEmpty());
        assertTrue(LanNotice.parse("LAN_NOTICE\tabcd1234\t" + Protocol.enc("a") + "\t" + Protocol.enc("x".repeat(301)) + "\t1").isEmpty(), "too long");
    }
}
