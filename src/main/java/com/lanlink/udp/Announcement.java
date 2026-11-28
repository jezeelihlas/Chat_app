package com.lanlink.udp;

import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Server advertisement sent to the multicast group every 2 s:
 * {@code ANNOUNCE name(b64) ip authPort chatPort filePort}.
 * A client that hears it can fill in the address and ports without typing them.
 */
public record Announcement(String serverName, String ip, int authPort, int chatPort, int filePort) {
    private static final Pattern IPV4 = Pattern.compile("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");

    public String toFrame() {
        return Frames.ANNOUNCE + "\t" + Protocol.enc(serverName) + "\t" + ip + "\t" + authPort + "\t" + chatPort + "\t" + filePort;
    }

    /**
     * Parses a datagram from the group. Anyone on the LAN can send to it, so every field is checked
     * and the IP must be a literal (never resolved through DNS).
     */
    public static Optional<Announcement> parse(String frame) {
        String[] fields = Protocol.fields(frame);
        if (fields.length != 6 || !fields[0].equals(Frames.ANNOUNCE) || !IPV4.matcher(fields[2]).matches()) return Optional.empty();
        try {
            String name = Protocol.dec(fields[1]);
            int auth = port(fields[3]), chat = port(fields[4]), file = port(fields[5]);
            if (name.isBlank() || name.length() > 64) return Optional.empty();
            return Optional.of(new Announcement(name, fields[2], auth, chat, file));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    private static int port(String value) {
        int port = Integer.parseInt(value);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("port out of range");
        return port;
    }

    @Override public String toString() {
        return serverName + "  -  " + ip + "  (chat " + chatPort + ", login " + authPort + ")";
    }
}
