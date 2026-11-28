package com.lanlink.udp;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Admin announcement multicast to every SYNQ client on the LAN:
 * {@code LAN_NOTICE noticeId from(b64) text(b64) timestamp}.
 * UDP can drop a datagram, so the server sends each notice twice and clients ignore a repeated id.
 */
public record LanNotice(String id, String from, String text, long timestamp) {
    public static final int MAX_TEXT = 300;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{4,40}");

    public String toFrame() {
        return Frames.LAN_NOTICE + "\t" + id + "\t" + Protocol.enc(from) + "\t" + Protocol.enc(text) + "\t" + timestamp;
    }

    public static Optional<LanNotice> parse(String frame) {
        String[] fields = Protocol.fields(frame);
        if (fields.length != 5 || !fields[0].equals(Frames.LAN_NOTICE) || !ID.matcher(fields[1]).matches()) return Optional.empty();
        try {
            String from = Protocol.dec(fields[2]), text = Protocol.dec(fields[3]);
            if (text.isBlank() || text.length() > MAX_TEXT || from.length() > 24) return Optional.empty();
            return Optional.of(new LanNotice(fields[1], from, text, Long.parseLong(fields[4])));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }
}
