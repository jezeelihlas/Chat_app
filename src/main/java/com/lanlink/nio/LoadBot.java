package com.lanlink.nio;

import com.lanlink.protocol.Protocol;
import com.lanlink.security.AuthClient;
import com.lanlink.security.TlsContexts;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Load generator for the M4 demo: opens N chat connections and makes every bot send a private
 * message to another bot every few seconds.
 *
 * The bots are themselves driven by ONE selector thread (non-blocking client channels), so
 * the load generator stays light while the server's monitor line shows how many threads the
 * server needs for the same clients.
 *
 * Usage: loadbot [count] [host] [chatPort] [--interval=seconds] [--auth-port=5443] [--no-login]
 * It logs in once over TLS (throwaway account) and every bot joins with that token as "account#N".
 * If the login service is unreachable (`server tcp`), bots join without a token.
 */
public final class LoadBot {
    private static final int OPEN_BATCH = 20;          // connections opened per ramp step
    private static final long OPEN_STEP_MILLIS = 100;  // pause between ramp steps

    private final InetSocketAddress server;
    private final int count;
    private final long intervalMillis;
    private final List<Bot> bots = new ArrayList<>();
    private final List<String> joinedIds = new ArrayList<>();
    private String token;
    private String botAccount = "bot";
    private long chatsSent, chatsReceived, failures;
    private String lastFailure = "";

    public LoadBot(InetSocketAddress server, int count, long intervalMillis) {
        this.server = server;
        this.count = count;
        this.intervalMillis = intervalMillis;
    }

    public static void main(String[] args) throws Exception {
        int count = 200;
        String host = "127.0.0.1";
        int port = 5000;
        int authPort = 5443;
        long intervalSeconds = 4;
        boolean login = true;
        int positional = 0;
        for (String arg : args) {
            if (arg.startsWith("--interval=")) intervalSeconds = Long.parseLong(arg.substring("--interval=".length()));
            else if (arg.startsWith("--auth-port=")) authPort = Integer.parseInt(arg.substring("--auth-port=".length()));
            else if (arg.equals("--no-login")) login = false;
            else if (positional == 0) { count = Integer.parseInt(arg); positional++; }
            else if (positional == 1) { host = arg; positional++; }
            else if (positional == 2) { port = Integer.parseInt(arg); positional++; }
            else throw new IllegalArgumentException("Usage: loadbot [count] [host] [chatPort] [--interval=seconds] [--auth-port=5443] [--no-login]");
        }
        if (count < 1 || count > NioChatServer.MAX_CLIENTS) throw new IllegalArgumentException("count must be 1.." + NioChatServer.MAX_CLIENTS);
        InetAddress address = InetAddress.getByName(host);
        LoadBot bot = new LoadBot(new InetSocketAddress(address, port), count, intervalSeconds * 1000);
        if (login) loginOnce(bot, host, address, authPort);
        bot.run();
    }

    /** One TLS login for a throwaway bot account; every bot connection reuses that token ("account#N"). */
    private static void loginOnce(LoadBot bot, String host, InetAddress address, int authPort) {
        try {
            AuthClient auth = new AuthClient(TlsContexts.clientFromSettings(), host, address, authPort);
            byte[] random = new byte[12];
            new SecureRandom().nextBytes(random);
            String account = "loadbot-" + HexFormat.of().formatHex(random, 0, 2);
            String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            auth.register(account, password);
            AuthClient.Login login = auth.login(account, password);
            bot.useToken(login.token(), login.username());
            System.out.println("[loadbot] logged in over TLS as " + login.username() + "; bots join as " + login.username() + "#N with its token");
        } catch (Exception ex) {
            System.out.println("[loadbot] TLS login on " + host + ":" + authPort + " failed (" + ex.getMessage()
                    + "); joining WITHOUT a token - only `server tcp` / `server tls` accept that");
        }
    }

    /** Opens the connections and runs the event loop until the process is stopped (Ctrl+C). */
    public void run() throws IOException {
        Selector selector = Selector.open();
        System.out.println("[loadbot] opening " + count + " connections to " + server + " from one selector thread");
        int opened = 0;
        long nextOpenAt = 0, nextReportAt = System.currentTimeMillis() + 5000;
        while (true) {
            long now = System.currentTimeMillis();
            // Ramp up gradually so the server's accept backlog is never flooded.
            if (opened < count && now >= nextOpenAt) {
                for (int i = 0; i < OPEN_BATCH && opened < count; i++, opened++) open(selector, opened + 1);
                nextOpenAt = now + OPEN_STEP_MILLIS;
            }
            selector.select(100);
            Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
            while (keys.hasNext()) {
                SelectionKey key = keys.next();
                keys.remove();
                Bot bot = (Bot) key.attachment();
                try {
                    if (key.isConnectable() && bot.channel.finishConnect()) { // TCP handshake finished
                        key.interestOps(SelectionKey.OP_READ);
                        String join = "JOIN\t" + Protocol.enc(botAccount + "#" + bot.number) + (token == null ? "" : "\t" + token);
                        queue(bot, key, join);
                    }
                    if (key.isValid() && key.isReadable()) read(bot, key);
                    if (key.isValid() && key.isWritable()) flush(bot, key);
                } catch (IOException ex) {
                    fail(bot, key, ex.getMessage());
                }
            }
            sendDueChats(selector, now);
            if (now >= nextReportAt) {
                nextReportAt = now + 5000;
                long open = bots.stream().filter(b -> b.channel.isOpen()).count();
                System.out.printf("[loadbot] open=%d joined=%d chatsSent=%d chatsReceived=%d failures=%d loadbotThreads=%d%s%n",
                        open, joinedIds.size(), chatsSent, chatsReceived, failures,
                        ManagementFactory.getThreadMXBean().getThreadCount(), lastFailure.isEmpty() ? "" : " lastFailure=" + lastFailure);
            }
        }
    }

    /** Optional session token for servers that require login on JOIN; account is the bot account name. */
    public void useToken(String token, String account) {
        this.token = token;
        this.botAccount = account;
    }

    private void open(Selector selector, int number) {
        try {
            SocketChannel channel = SocketChannel.open();
            channel.configureBlocking(false); // connect() returns immediately; OP_CONNECT reports completion
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            Bot bot = new Bot(number, channel);
            bots.add(bot);
            if (channel.connect(server)) channel.register(selector, SelectionKey.OP_READ, bot);
            else channel.register(selector, SelectionKey.OP_CONNECT, bot);
        } catch (IOException ex) {
            failures++;
            lastFailure = ex.getMessage();
        }
    }

    private void read(Bot bot, SelectionKey key) throws IOException {
        int read = bot.channel.read(bot.input);
        if (read < 0) throw new IOException("server closed connection");
        for (String frame : FrameDecoder.drain(bot.input)) {
            String[] fields = Protocol.fields(frame);
            switch (fields[0]) {
                case "IDENTITY" -> {
                    bot.sessionId = fields[1];
                    joinedIds.add(bot.sessionId);
                    bot.nextChatAt = System.currentTimeMillis() + ThreadLocalRandom.current().nextLong(intervalMillis);
                }
                case "CHAT" -> chatsReceived++;
                case "ERROR" -> lastFailure = Protocol.dec(fields[1]);
                default -> { } // roster, notices, receipts: read and discard
            }
        }
    }

    private void sendDueChats(Selector selector, long now) {
        if (joinedIds.size() < 2) return;
        for (Bot bot : bots) {
            if (bot.sessionId == null || !bot.channel.isOpen() || now < bot.nextChatAt) continue;
            String target;
            do target = joinedIds.get(ThreadLocalRandom.current().nextInt(joinedIds.size())); while (target.equals(bot.sessionId));
            SelectionKey key = bot.channel.keyFor(selector);
            if (key == null || !key.isValid()) continue;
            try {
                queue(bot, key, "CHAT\t" + Protocol.enc("load test message " + (++bot.sent) + " from bot #" + bot.number) + "\t" + target);
                chatsSent++;
            } catch (IOException ex) {
                fail(bot, key, ex.getMessage());
            }
            bot.nextChatAt = now + intervalMillis;
        }
    }

    private void queue(Bot bot, SelectionKey key, String frame) throws IOException {
        bot.output.add(ByteBuffer.wrap(Protocol.frame(frame)));
        key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
    }

    private void flush(Bot bot, SelectionKey key) throws IOException {
        while (!bot.output.isEmpty()) {
            ByteBuffer buffer = bot.output.peek();
            bot.channel.write(buffer);
            if (buffer.hasRemaining()) return;
            bot.output.poll();
        }
        key.interestOps(key.interestOps() & ~SelectionKey.OP_WRITE);
    }

    private void fail(Bot bot, SelectionKey key, String reason) {
        failures++;
        lastFailure = reason == null ? "connection failed" : reason;
        key.cancel();
        try { bot.channel.close(); } catch (IOException ignored) { }
        if (bot.sessionId != null) joinedIds.remove(bot.sessionId);
    }

    private static final class Bot {
        final int number;
        final SocketChannel channel;
        final ByteBuffer input = ByteBuffer.allocate(Protocol.MAX_FRAME + 4);
        final Queue<ByteBuffer> output = new ArrayDeque<>();
        String sessionId;
        long nextChatAt;
        long sent;

        Bot(int number, SocketChannel channel) {
            this.number = number;
            this.channel = channel;
        }
    }
}
