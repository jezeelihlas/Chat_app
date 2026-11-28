package com.lanlink.server;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Console logging for the servers.
 * Per-message events (chat routed, UDP heartbeat, joins) are rate limited per category,
 * so a 200-client load test cannot bury the periodic monitor and demo lines.
 */
public final class Log {
    private static final int EVENTS_PER_SECOND = 8;
    private static final Map<String, Window> WINDOWS = new ConcurrentHashMap<>();

    private Log() { }

    /** Always printed (start-up, monitor, security decisions). */
    public static void info(String line) {
        System.out.println(line);
    }

    public static void warn(String line) {
        System.err.println(line);
    }

    /** Printed unless this category already logged EVENTS_PER_SECOND lines in the current second. */
    public static void event(String category, String line) {
        Window window = WINDOWS.computeIfAbsent(category, key -> new Window());
        String summary = null;
        boolean print;
        synchronized (window) {
            long second = System.currentTimeMillis() / 1000;
            if (second != window.second) {
                if (window.suppressed > 0) summary = "  ... " + window.suppressed + " more '" + category + "' log lines suppressed";
                window.second = second;
                window.count = 0;
                window.suppressed = 0;
            }
            print = ++window.count <= EVENTS_PER_SECOND;
            if (!print) window.suppressed++;
        }
        if (summary != null) System.out.println(summary);
        if (print) System.out.println(line);
    }

    private static final class Window {
        long second;
        int count;
        int suppressed;
    }
}
