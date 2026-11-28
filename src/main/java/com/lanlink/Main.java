package com.lanlink;

import com.lanlink.client.ChatClient;
import com.lanlink.nio.LoadBot;
import com.lanlink.security.ReplayDemo;
import com.lanlink.server.ChatServer;
import com.lanlink.server.SynqServer;

import java.util.Arrays;
import java.util.Locale;

/** Command line entry point for the SYNQ client, the servers and the demo tools. */
public final class Main {
    private Main() { }

    private static final String USAGE = String.join(System.lineSeparator(),
            "Usage:",
            "  (no arguments)                       start the Swing client",
            "  client [--mode=tcp|tls]              legacy client modes for the comparison servers",
            "  server [nio|tcp|tls] [port] [bind]   start a server (default: nio on 5000)",
            "  loadbot [count] [host] [port]        open many bot connections (M4 demo)",
            "  replay-demo [host] [authPort]        resend a captured LOGIN to show replay rejection (M5 demo)");

    public static void main(String[] args) throws Exception {
        if (args.length == 0) { ChatClient.launch(); return; }
        if (args[0].equalsIgnoreCase("loadbot")) { LoadBot.main(Arrays.copyOfRange(args, 1, args.length)); return; }
        if (args[0].equalsIgnoreCase("replay-demo")) { ReplayDemo.main(Arrays.copyOfRange(args, 1, args.length)); return; }
        if (args[0].equalsIgnoreCase("client") || args[0].startsWith("--client-mode=")) {
            String clientMode = args[0].startsWith("--client-mode=") ? args[0].substring("--client-mode=".length()) : "tcp";
            for (int i = 1; i < args.length; i++) {
                if (args[i].startsWith("--mode=")) clientMode = args[i].substring("--mode=".length());
                else if (args[i].equals("--mode") && i + 1 < args.length) clientMode = args[++i];
                else throw new IllegalArgumentException("Unknown client option: " + args[i]);
            }
            if (!clientMode.equalsIgnoreCase("tcp") && !clientMode.equalsIgnoreCase("tls")) throw new IllegalArgumentException("Client mode must be tcp or tls");
            System.setProperty("lanlink.client.mode", clientMode.equalsIgnoreCase("tls") ? "tls" : "classic"); ChatClient.launch(); return;
        }
        if (!args[0].equalsIgnoreCase("server") && !args[0].startsWith("--mode=")) {
            System.err.println(USAGE);
            return;
        }
        String mode = args[0].startsWith("--mode=") ? args[0].substring("--mode=".length()) : "nio", bind = "0.0.0.0";
        int port = 5000;
        for (int i = 1; i < args.length; i++) {
            String value = args[i];
            if (i == 1 && !value.startsWith("--") && !value.chars().allMatch(Character::isDigit)) { mode = value; continue; }
            if (value.startsWith("--mode=")) mode = value.substring("--mode=".length());
            else if (value.equals("--mode") && i + 1 < args.length) mode = args[++i];
            else if (value.startsWith("--port=")) port = Integer.parseInt(value.substring("--port=".length()));
            else if (value.equals("--port") && i + 1 < args.length) port = Integer.parseInt(args[++i]);
            else if (value.startsWith("--bind=")) bind = value.substring("--bind=".length());
            else if (value.equals("--bind") && i + 1 < args.length) bind = args[++i];
            else if (!value.startsWith("--") && port == 5000 && value.chars().allMatch(Character::isDigit)) port = Integer.parseInt(value);
            else if (!value.startsWith("--")) bind = value;
            else throw new IllegalArgumentException("Unknown server option: " + value);
        }
        if (port < 1 || port > 65532) throw new IllegalArgumentException("Port must be between 1 and 65532 (UDP uses port + 1, files port + 2)");
        mode = mode.toLowerCase(Locale.ROOT);
        if (mode.equals("classic")) mode = "tcp";
        if (!mode.equals("tcp") && !mode.equals("nio") && !mode.equals("tls")) throw new IllegalArgumentException("Mode must be nio, tcp, or tls");
        System.out.println("Starting SYNQ server mode=" + mode + " bind=" + bind + " port=" + port);
        if (mode.equals("nio")) SynqServer.start(bind, port); // integrated: TLS login + NIO chat + UDP (+ files, multicast)
        else ChatServer.start(mode, bind, port);              // comparison modes: chat + UDP only, no login
    }
}
