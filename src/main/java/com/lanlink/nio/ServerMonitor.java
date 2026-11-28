package com.lanlink.nio;

import com.lanlink.server.Log;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

/**
 * Prints the live JVM thread count next to the number of connected clients every few seconds.
 * With `server nio` the thread count stays flat as LoadBot adds clients; with `server tcp`
 * it grows by one thread per client.
 */
public final class ServerMonitor {
    private ServerMonitor() { }

    public static ScheduledExecutorService start(String mode, IntSupplier connectedClients) {
        long seconds = Long.getLong("synq.monitor.seconds", 5);
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "synq-monitor");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleAtFixedRate(() -> Log.info(String.format(
                "[monitor] mode=%s clients=%d jvmThreads=%d peakThreads=%d",
                mode, connectedClients.getAsInt(), threads.getThreadCount(), threads.getPeakThreadCount())),
                seconds, seconds, TimeUnit.SECONDS);
        return timer;
    }
}
