package com.lanlink.client;

import com.lanlink.chat.ChatHistory;
import com.lanlink.chat.ChatMessage;
import com.lanlink.protocol.Frames;
import com.lanlink.protocol.Protocol;
import com.lanlink.security.AuthClient;
import com.lanlink.security.Role;
import com.lanlink.security.TlsContexts;
import com.lanlink.security.UserStore;
import com.lanlink.tcp.ConnectionErrors;
import com.lanlink.tcp.FrameReader;
import com.lanlink.tcp.ReceiptBook;
import com.lanlink.transfer.FileTransferClient;
import com.lanlink.transfer.TransferWindow;
import com.lanlink.udp.Announcement;
import com.lanlink.udp.DiscoveryListener;
import com.lanlink.udp.LanNotice;
import com.lanlink.udp.MulticastAnnouncer;
import javax.net.ssl.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.prefs.Preferences;

public final class ChatClient {
    private final Preferences preferences = Preferences.userNodeForPackage(ChatClient.class);
    private ThemeMode themeMode;
    private Color BG, SIDEBAR, SURFACE, SURFACE_2, ACCENT, ACCENT_DARK, FG, MUTED, BRAND_BG, BRAND_MUTED, FOOTER_BG, OWN_META, INCOMING_NAME;
    private enum ThemeMode { DARK, LIGHT }
    private final ChatHistory history = new ChatHistory();
    /** M1: if nothing arrives for this long the client probes with TCP_PING; a second silent period ends the connection. */
    private static final int READ_TIMEOUT_MILLIS = Integer.getInteger("synq.readTimeoutMs", 10_000);
    private static final int CONNECT_TIMEOUT_MILLIS = 5000;
    private final ReceiptBook receipts = new ReceiptBook();
    private final Set<String> readReceiptsSent = new HashSet<>();
    private volatile String connectedHost = "";
    private volatile int connectedPort;
    /** M5: TLS login service port (manual default; multicast discovery can override it). */
    private int authPort = Integer.getInteger("synq.auth.port", 5443);
    private JPasswordField passwordField;
    private JButton registerButton;
    private volatile String sessionToken;
    private volatile Role sessionRole = Role.USER;
    /** M2 demo flag: -Dsynq.demo.udploss=20 skips about 20% of HEARTBEAT datagrams so the server's loss counter moves. */
    private static final int UDP_LOSS_PERCENT = Math.max(0, Math.min(100, Integer.getInteger("synq.demo.udploss", 0)));
    private static final long HEARTBEAT_INTERVAL_MILLIS = 2000;
    private volatile String udpLossText = "";
    private final Set<String> awayUsers = new HashSet<>();
    private final DefaultListModel<Announcement> discoveredServers = new DefaultListModel<>();
    private final Map<String, Long> discoveredSeenAt = new HashMap<>();
    private volatile DiscoveryListener discovery;
    private Announcement selectedServer;
    private JPanel lanBanner;
    private JLabel lanBannerText;
    private FileTransferClient transferClient;
    private TransferWindow transferWindow;
    private final Map<String, JCheckBox> recipientChecks = new LinkedHashMap<>();
    private final Map<String, String> knownUsers = new LinkedHashMap<>();
    private final Set<String> chosenRecipientIds = new LinkedHashSet<>();
    private final Map<String, TypingUser> typingUsers = new HashMap<>();
    private JFrame frame;
    private JTextField user, host, port, rosterSearch;
    private JTextArea input;
    private JButton connectButton;
    private JPanel messages, roster, detailsPanel, appRoot;
    private JPanel conversationList;
    private JScrollPane messageScroll;
    private JLabel status, onlineCount, recipientHint, typingIndicator;
    private JLabel detailName, detailStatus, detailAbout, connectionInfo, audienceDetails;
    private JLabel networkStatusLabel;
    private JLabel conversationTitle, conversationSubtitle;
    private JButton detailsToggle;
    private boolean detailsExpanded = true;
    private boolean activeTls;
    private String activeConversationId = "*";
    private JCheckBox everyone;
    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private DatagramSocket heartbeat;
    private InetAddress serverAddress;
    private ExecutorService writer;
    private javax.swing.Timer typingIdleTimer, typingExpiryTimer;
    private volatile boolean connected;
    private final ConcurrentMap<String, Long> pendingUdpPings = new ConcurrentHashMap<>();
    private final AtomicLong udpSequence = new AtomicLong();
    private volatile long lastUdpResponseNanos;
    private volatile long udpStartedNanos;
    private volatile long lastUdpLatencyMillis = -1;
    private volatile String negotiatedTlsVersion = "", negotiatedTlsCipher = "";
    private boolean localTyping, updatingRecipients, everyoneMode = true;
    private String rosterFilter = "";
    private String currentUser = "";
    private volatile String selfId = "";

    public static void launch() { SwingUtilities.invokeLater(() -> new ChatClient().showConnect()); }

    private ChatClient() {
        String savedTheme = preferences.get("theme", "DARK");
        try { themeMode = ThemeMode.valueOf(savedTheme); } catch (IllegalArgumentException ex) { themeMode = ThemeMode.DARK; }
        applyPalette();
        startDiscovery(); // M2: listen for server announcements for the whole lifetime of the client
    }

    private void applyPalette() {
        if (themeMode == ThemeMode.DARK) {
            BG = new Color(0x080D10); SIDEBAR = new Color(0x1B2024); SURFACE = new Color(0x15191D); SURFACE_2 = new Color(0x20272B);
            ACCENT = new Color(0x00D7CF); ACCENT_DARK = new Color(0x244447); FG = new Color(0xF5F7F8); MUTED = new Color(0x9EADB4);
            BRAND_BG = new Color(0x080D10); BRAND_MUTED = MUTED; FOOTER_BG = new Color(0x15191D); OWN_META = new Color(0xC6F7F4); INCOMING_NAME = new Color(0x79E5DF);
        } else {
            BG = new Color(0xF4F7F8); SIDEBAR = Color.WHITE; SURFACE = new Color(0xEAF0F2); SURFACE_2 = Color.WHITE;
            ACCENT = new Color(0x008F89); ACCENT_DARK = new Color(0xD6F1EF); FG = new Color(0x172326); MUTED = new Color(0x66787D);
            BRAND_BG = new Color(0xF4F7F8); BRAND_MUTED = MUTED; FOOTER_BG = new Color(0xEDF2F3); OWN_META = new Color(0x376E6B); INCOMING_NAME = new Color(0x087F79);
        }
        UIManager.put("ScrollBar.thumb", ACCENT); UIManager.put("ScrollBar.track", SURFACE);
    }

    private void showConnect() {
        frame = new JFrame("SYNQ | Local Chat"); frame.setIconImage(SynqLogo.iconImage(64)); frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { disconnect(); frame.dispose(); } });
        // M1: a message counts as read only when its conversation is on screen in the focused window.
        frame.addWindowFocusListener(new WindowAdapter() { @Override public void windowGainedFocus(WindowEvent e) { acknowledgeVisibleMessages(); } });
        boolean secure = clientMode().equals("secure");
        frame.setMinimumSize(new Dimension(760, secure ? 640 : 560)); frame.setSize(900, secure ? 700 : 620); frame.setLocationRelativeTo(null);
        JPanel shell = new JPanel(new GridLayout(1, 2)); shell.setBackground(BG);
        JPanel brand = new JPanel(); brand.setBackground(BRAND_BG); brand.setBorder(new EmptyBorder(48, 42, 42, 38)); brand.setLayout(new BoxLayout(brand, BoxLayout.Y_AXIS));
        JLabel logoArtwork = new JLabel(SynqLogo.fullLogoIcon(220)); logoArtwork.setAlignmentX(Component.LEFT_ALIGNMENT);
        brand.add(logoArtwork); brand.add(Box.createVerticalStrut(18));
        JLabel pitch = new JLabel("Private chat on your local network."); pitch.setForeground(MUTED); pitch.setFont(new Font("SansSerif", Font.PLAIN, 15)); brand.add(pitch); brand.add(Box.createVerticalStrut(26));
        // M2: servers heard on the multicast group; clicking one fills in the address and ports
        JLabel lanHeading = fieldLabel("SERVERS ON THIS LAN (MULTICAST)"); brand.add(lanHeading); brand.add(Box.createVerticalStrut(6));
        JList<Announcement> serverList = new JList<>(discoveredServers); serverList.setBackground(SURFACE); serverList.setForeground(FG); serverList.setFont(new Font("SansSerif", Font.PLAIN, 12)); serverList.setSelectionBackground(ACCENT_DARK); serverList.setSelectionForeground(FG);
        serverList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); serverList.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) useDiscoveredServer(serverList.getSelectedValue()); });
        JScrollPane serverScroll = new JScrollPane(serverList); serverScroll.setBorder(BorderFactory.createLineBorder(borderColor())); serverScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        serverScroll.setPreferredSize(new Dimension(300, 120)); serverScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 120)); brand.add(serverScroll); brand.add(Box.createVerticalStrut(6));
        JLabel lanHint = new JLabel("<html>Click a server to fill in its address, or type it manually.</html>"); lanHint.setForeground(MUTED); lanHint.setFont(new Font("SansSerif", Font.PLAIN, 11)); lanHint.setAlignmentX(Component.LEFT_ALIGNMENT); brand.add(lanHint);
        brand.add(Box.createVerticalGlue());
        JLabel note = new JLabel("PRIVATE BY DESIGN  /  NO INTERNET REQUIRED"); note.setForeground(BRAND_MUTED); note.setFont(new Font("SansSerif", Font.BOLD, 10)); brand.add(note);
        JPanel form = new JPanel(); form.setBackground(BG); form.setBorder(new EmptyBorder(48, 48, 40, 48)); form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        JLabel heading = new JLabel(secure ? "Sign in to SYNQ" : "Connect to chat"); heading.setFont(new Font("SansSerif", Font.BOLD, 25)); heading.setForeground(FG);
        JLabel sub = new JLabel(secure ? "Password checked over TLS, then chat on the LAN" : "Chat with people on your local network"); sub.setForeground(MUTED); sub.setFont(new Font("SansSerif", Font.PLAIN, 13));
        form.add(Box.createVerticalGlue()); form.add(heading); form.add(Box.createVerticalStrut(8)); form.add(sub); form.add(Box.createVerticalStrut(secure ? 22 : 30));
        form.add(fieldLabel(secure ? "USERNAME" : "YOUR NAME")); user = field(preferences.get("displayName", "Guest")); form.add(user); form.add(Box.createVerticalStrut(secure ? 12 : 18));
        if (secure) {
            form.add(fieldLabel("PASSWORD")); passwordField = new JPasswordField(); styleField(passwordField); form.add(passwordField); form.add(Box.createVerticalStrut(12));
        }
        form.add(fieldLabel("SERVER ADDRESS")); host = field(preferences.get("serverHost", "127.0.0.1")); form.add(host); form.add(Box.createVerticalStrut(secure ? 12 : 18));
        form.add(fieldLabel(secure ? "CHAT PORT" : "TCP PORT")); port = field(preferences.get("serverPort", "5000")); form.add(port); form.add(Box.createVerticalStrut(16));
        JButton appearance = smallButton(themeMode == ThemeMode.DARK ? "Switch to Light Mode" : "Switch to Dark Mode"); appearance.setAlignmentX(Component.LEFT_ALIGNMENT); form.add(appearance); form.add(Box.createVerticalStrut(16));
        appearance.addActionListener(e -> switchConnectionTheme());
        connectButton = button(secure ? "Log in" : "Connect to SYNQ");
        if (secure) {
            registerButton = smallButton("Create account"); registerButton.addActionListener(e -> connect(true));
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)); actions.setOpaque(false); actions.setAlignmentX(Component.LEFT_ALIGNMENT);
            actions.add(connectButton); actions.add(Box.createHorizontalStrut(10)); actions.add(registerButton); actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46)); form.add(actions);
            passwordField.addActionListener(e -> connect());
        } else { connectButton.setAlignmentX(Component.LEFT_ALIGNMENT); form.add(connectButton); }
        status = new JLabel("  ●  Not connected"); status.setForeground(MUTED); status.setFont(new Font("SansSerif", Font.PLAIN, 12)); status.setBorder(new EmptyBorder(16, 0, 0, 0)); form.add(status); form.add(Box.createVerticalGlue());
        connectButton.addActionListener(e -> connect()); user.addActionListener(e -> connect()); host.addActionListener(e -> connect()); port.addActionListener(e -> connect());
        shell.add(brand); shell.add(form); frame.setContentPane(shell); frame.getRootPane().setDefaultButton(connectButton); frame.setVisible(true);
    }

    /** "secure" (default: TLS login + NIO chat with a token), "classic" (plain JOIN) or "tls" (full-TLS chat). */
    private static String clientMode() { return System.getProperty("lanlink.client.mode", "secure").toLowerCase(Locale.ROOT); }

    private void connect() { connect(false); }

    /** Login, socket connect and JOIN happen off the Swing event thread. */
    private void connect(boolean createAccount) {
        if (connectButton != null) connectButton.setEnabled(false);
        if (registerButton != null) registerButton.setEnabled(false);
        String address = host.getText().trim(), name = user.getText().trim(), mode = clientMode();
        boolean secure = mode.equals("secure");
        int portNumber;
        try { portNumber = Integer.parseInt(port.getText().trim()); if (portNumber < 1 || portNumber > 65534) throw new NumberFormatException(); }
        catch (NumberFormatException ex) { connectFailed("Port must be between 1 and 65534"); return; }
        if (name.isBlank() || name.length() > 24) { connectFailed("Name must be between 1 and 24 characters"); return; }
        String secret = secure ? new String(passwordField.getPassword()) : "";
        if (secure) { try { UserStore.validate(name, secret); } catch (IllegalArgumentException invalid) { connectFailed(invalid.getMessage()); return; } }
        preferences.put("displayName", name); preferences.put("serverHost", address); preferences.put("serverPort", Integer.toString(portNumber));
        status.setText(secure ? "  ●  Signing in over TLS..." : "  ●  Connecting...");
        final int tcpPort = portNumber, loginPort = authPort;
        AtomicInteger stagePort = new AtomicInteger(tcpPort); // which port the current step talks to (for error messages)
        new SwingWorker<ConnectionResult, Void>() {
            @Override protected ConnectionResult doInBackground() throws Exception {
                InetAddress resolved = InetAddress.getByName(address);
                String account = name, token = null; Role role = Role.USER;
                if (secure) {
                    // M5: password only travels inside TLS (5443); the server answers with a session token.
                    stagePort.set(loginPort);
                    AuthClient auth = new AuthClient(TlsContexts.clientFromSettings(), address, resolved, loginPort);
                    if (createAccount) auth.register(name, secret);
                    AuthClient.Login login = auth.login(name, secret);
                    account = login.username(); token = login.token(); role = login.role();
                    stagePort.set(tcpPort);
                }
                Socket connectedSocket;
                String tlsVersion = "", tlsCipher = "";
                if (mode.equals("tls")) {
                    SSLSocket ssl = TlsContexts.connect(TlsContexts.clientFromSettings(), address, resolved, tcpPort, CONNECT_TIMEOUT_MILLIS);
                    tlsVersion = ssl.getSession().getProtocol(); tlsCipher = ssl.getSession().getCipherSuite(); connectedSocket = ssl;
                } else { Socket tcp = new Socket(); tcp.connect(new InetSocketAddress(resolved, tcpPort), CONNECT_TIMEOUT_MILLIS); connectedSocket = tcp; }
                connectedSocket.setTcpNoDelay(true); connectedSocket.setKeepAlive(true);
                connectedSocket.setSoTimeout(READ_TIMEOUT_MILLIS); // M1: blocking reads give up after this long (SocketTimeoutException)
                DataInputStream serverInput = new DataInputStream(connectedSocket.getInputStream());
                OutputStream stream = connectedSocket.getOutputStream(); stream.write(Protocol.frame("JOIN\t" + Protocol.enc(account) + (token == null ? "" : "\t" + token))); stream.flush();
                String[] identity = Protocol.fields(Protocol.read(serverInput));
                if (identity[0].equals("ERROR") && identity.length > 1) {
                    connectedSocket.close();
                    String reason = Protocol.dec(identity[1]);
                    throw new AuthClient.AuthException(secure ? reason : reason + ". This server requires login: start the client without --mode=tcp.");
                }
                if (!identity[0].equals("IDENTITY") || identity.length < 2) throw new IOException("Server did not assign a session ID");
                return new ConnectionResult(connectedSocket, resolved, serverInput, identity[1], tlsVersion, tlsCipher, account, role, token);
            }
            @Override protected void done() {
                try {
                    ConnectionResult result = get(); socket = result.socket(); serverAddress = result.address();
                    in = result.input(); out = socket.getOutputStream(); currentUser = result.account(); selfId = result.sessionId(); negotiatedTlsVersion = result.tlsVersion(); negotiatedTlsCipher = result.tlsCipher();
                    sessionRole = result.role(); sessionToken = result.token();
                    connectedHost = address; connectedPort = tcpPort;
                    if (!negotiatedTlsVersion.isEmpty()) System.out.println("TLS client negotiated protocol=" + negotiatedTlsVersion + " cipher=" + negotiatedTlsCipher);
                    if (sessionToken != null) {
                        System.out.println("Logged in over TLS as " + currentUser + " role=" + sessionRole + "; joined NIO chat with session token");
                        int filePort = selectedServer != null && selectedServer.ip().equals(result.address().getHostAddress()) && selectedServer.chatPort() == tcpPort ? selectedServer.filePort() : tcpPort + 2;
                        transferClient = new FileTransferClient(result.address(), filePort, sessionToken, selfId, Path.of("synq-downloads", currentUser));
                    }
                    writer = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "synq-writer"); t.setDaemon(true); return t; });
                    connected = true; showChat(mode.equals("tls"));
                    Thread reader = new Thread(ChatClient.this::readLoop, "synq-reader"); reader.setDaemon(true); reader.start(); startHeartbeat(tcpPort);
                } catch (Exception ex) {
                    System.err.println("Connect failed: " + ex);
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    if (cause instanceof AuthClient.AuthException refused) connectFailed((createAccount ? "Could not sign up: " : "Login failed: ") + refused.getMessage());
                    else {
                        String message = ConnectionErrors.describe(ex, address, stagePort.get());
                        if (secure && stagePort.get() == loginPort) message += "\n\n(Step: TLS login on port " + loginPort + ". Is the server running in the default `server` mode?)";
                        connectFailed(message);
                    }
                }
            }
        }.execute();
    }

    private void switchConnectionTheme() {
        String savedName = user.getText(), savedHost = host.getText(), savedPort = port.getText();
        themeMode = themeMode == ThemeMode.DARK ? ThemeMode.LIGHT : ThemeMode.DARK;
        preferences.put("theme", themeMode.name()); applyPalette(); frame.dispose(); showConnect();
        user.setText(savedName); host.setText(savedHost); port.setText(savedPort);
    }

    private void connectFailed(String message) {
        if (connectButton != null) connectButton.setEnabled(true);
        if (registerButton != null) registerButton.setEnabled(true);
        if (status != null) status.setText("  ●  Not connected");
        JOptionPane.showMessageDialog(frame, message, "Connection failed", JOptionPane.ERROR_MESSAGE);
    }

    private void startHeartbeat(int tcpPort) {
        try { heartbeat = new DatagramSocket(); heartbeat.setSoTimeout(1000); }
        catch (SocketException ex) { updateNetworkStatus("UDP unavailable", -1); return; }
        DatagramSocket current = heartbeat; InetAddress address = serverAddress; int udpPort = tcpPort + 1; udpStartedNanos = System.nanoTime();
        udpSequence.set(0); udpLossText = "";
        if (UDP_LOSS_PERCENT > 0) System.out.println("DEMO: -Dsynq.demo.udploss=" + UDP_LOSS_PERCENT + " -> about " + UDP_LOSS_PERCENT + "% of HEARTBEAT datagrams will not be sent");
        Thread receiver = new Thread(() -> {
            byte[] buffer = new byte[256];
            while (connected && !current.isClosed()) try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length); current.receive(packet);
                if (!packet.getAddress().equals(address) || packet.getPort() != udpPort) continue;
                String response = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8); String[] fields = response.split("\\t", -1);
                if (fields.length == 2 && fields[0].equals("PONG")) {
                    Long sentAt = pendingUdpPings.remove(fields[1]); if (sentAt == null) continue;
                    long latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sentAt); lastUdpLatencyMillis = latency; lastUdpResponseNanos = System.nanoTime();
                    System.out.println("UDP PONG id=" + fields[1] + " endpoint=" + packet.getSocketAddress() + " latencyMs=" + latency);
                    SwingUtilities.invokeLater(() -> updateNetworkStatus(null, latency));
                } else if (fields.length == 5 && fields[0].equals(Frames.HEARTBEAT_ACK)) {
                    // M2: the server's view of our heartbeats, worked out from gaps in the sequence numbers
                    long received = Long.parseLong(fields[2]), missed = Long.parseLong(fields[3]), late = Long.parseLong(fields[4]);
                    long total = received + missed;
                    udpLossText = String.format("UDP loss %.0f%% (%d/%d missed%s)", total == 0 ? 0.0 : 100.0 * missed / total, missed, total, late > 0 ? ", " + late + " late" : "");
                    long latency = lastUdpLatencyMillis; lastUdpResponseNanos = System.nanoTime();
                    SwingUtilities.invokeLater(() -> updateNetworkStatus(null, latency));
                }
            } catch (SocketTimeoutException ignored) {
                long reference = lastUdpResponseNanos == 0 ? udpStartedNanos : lastUdpResponseNanos;
                if (System.nanoTime() - reference > TimeUnit.SECONDS.toNanos(8)) SwingUtilities.invokeLater(() -> updateNetworkStatus("UDP timeout · TCP connected", -1));
            } catch (IOException ex) { if (!current.isClosed()) System.err.println("UDP receive failed: " + ex.getMessage()); }
        }, "synq-udp-receiver"); receiver.setDaemon(true); receiver.start();

        Thread pulse = new Thread(() -> {
            while (connected && !current.isClosed()) try {
                if (selfId.isEmpty()) { Thread.sleep(100); continue; }
                String sequence = Long.toUnsignedString(udpSequence.incrementAndGet()); // 1, 2, 3... lets the server spot gaps
                if (UDP_LOSS_PERCENT > 0 && ThreadLocalRandom.current().nextInt(100) < UDP_LOSS_PERCENT) {
                    System.out.println("DEMO udploss: HEARTBEAT seq=" + sequence + " dropped (not sent)"); // simulated lost datagram
                } else {
                    sendDatagram(current, "HEARTBEAT\t" + selfId + "\t" + sequence, address, udpPort);
                }
                pendingUdpPings.put(sequence, System.nanoTime());
                sendDatagram(current, "PING\t" + sequence + "\t" + selfId, address, udpPort);
                long cutoff = System.nanoTime() - TimeUnit.SECONDS.toNanos(15); pendingUdpPings.entrySet().removeIf(entry -> entry.getValue() < cutoff);
                Thread.sleep(HEARTBEAT_INTERVAL_MILLIS);
            } catch (Exception ex) { if (!current.isClosed()) System.err.println("UDP send failed: " + ex.getMessage()); }
        }, "synq-udp-heartbeat"); pulse.setDaemon(true); pulse.start();
    }

    private void sendDatagram(DatagramSocket socket, String value, InetAddress address, int port) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8); socket.send(new DatagramPacket(data, data.length, address, port));
        System.out.println("UDP sent " + value.substring(0, value.indexOf('\t')) + " endpoint=" + address.getHostAddress() + ":" + port + " localPort=" + socket.getLocalPort());
    }

    private void updateNetworkStatus(String warning, long latency) {
        if (networkStatusLabel == null) return;
        String loss = udpLossText.isEmpty() ? "" : " · " + udpLossText;
        if (warning != null) { networkStatusLabel.setText("●  " + (activeTls ? "TLS" : "TCP") + " · " + warning + loss); networkStatusLabel.setForeground(new Color(0xE6B85C)); }
        else { networkStatusLabel.setText("●  " + (activeTls ? "TLS" : "TCP") + " · " + (latency >= 0 ? latency + " ms" : "measuring") + loss); networkStatusLabel.setForeground(activeTls ? new Color(89, 207, 157) : ACCENT); }
        if (connectionInfo != null) connectionInfo.setText("<html>" + (activeTls ? negotiatedTlsVersion + "<br>" : "") + (sessionToken != null ? "Signed in via TLS · role " + sessionRole + "<br>" : "")
                + serverAddress.getHostAddress() + ":" + (port == null ? "" : port.getText().trim()) + "<br>UDP RTT: " + (latency >= 0 ? latency + " ms" : warning == null ? "waiting for response" : warning)
                + (udpLossText.isEmpty() ? "" : "<br>" + udpLossText) + "</html>");
    }

    // ---------- M2: multicast discovery and LAN announcements ----------

    /** Joins the multicast group on a background thread (socket work stays off the EDT). */
    private void startDiscovery() {
        Thread starter = new Thread(() -> {
            try {
                discovery = DiscoveryListener.start(MulticastAnnouncer.groupFromSettings(),
                        found -> SwingUtilities.invokeLater(() -> serverDiscovered(found)),
                        notice -> SwingUtilities.invokeLater(() -> showLanNotice(notice)));
                System.out.println("Listening for SYNQ servers on multicast " + MulticastAnnouncer.groupFromSettings());
            } catch (IOException ex) {
                System.err.println("Multicast discovery unavailable: " + ex.getMessage() + " (type the server address instead)");
            }
        }, "synq-discovery-start");
        starter.setDaemon(true); starter.start();
        new javax.swing.Timer(1000, e -> expireDiscoveredServers()).start();
    }

    private void serverDiscovered(Announcement found) {
        String key = found.ip() + ":" + found.chatPort();
        boolean known = discoveredSeenAt.containsKey(key);
        discoveredSeenAt.put(key, System.currentTimeMillis());
        if (known) return;
        discoveredServers.addElement(found);
        System.out.println("Discovered by multicast: " + found);
    }

    private void expireDiscoveredServers() {
        long cutoff = System.currentTimeMillis() - 7000; // three missed announcements
        for (int i = discoveredServers.size() - 1; i >= 0; i--) {
            Announcement server = discoveredServers.get(i); String key = server.ip() + ":" + server.chatPort();
            if (discoveredSeenAt.getOrDefault(key, 0L) < cutoff) { discoveredServers.remove(i); discoveredSeenAt.remove(key); }
        }
    }

    private void useDiscoveredServer(Announcement server) {
        if (server == null || host == null) return;
        selectedServer = server;
        host.setText(server.ip()); port.setText(Integer.toString(server.chatPort())); authPort = server.authPort();
        if (status != null) status.setText("  ●  Selected " + server.serverName() + " (login " + server.authPort() + ", files " + server.filePort() + ")");
    }

    private void showLanNotice(LanNotice notice) {
        System.out.println("MULTICAST LAN_NOTICE from " + notice.from() + ": " + notice.text());
        if (lanBanner != null && lanBannerText != null && messages != null) {
            lanBannerText.setText("<html><b>LAN announcement from " + escapeHtml(notice.from()) + ":</b> " + escapeHtml(notice.text()) + "</html>");
            lanBanner.setVisible(true); lanBanner.revalidate();
            addNotice("LAN announcement from " + notice.from() + ": " + notice.text());
        } else if (status != null) {
            status.setText("  ●  LAN announcement from " + notice.from() + ": " + notice.text());
        }
    }

    private void promptAnnouncement() {
        String text = JOptionPane.showInputDialog(frame, "Message for every SYNQ client on this LAN (admins only):", "LAN announcement", JOptionPane.PLAIN_MESSAGE);
        if (text != null && !text.isBlank()) sendAsync(Frames.ANNOUNCE_REQUEST + "\t" + Protocol.enc(text.strip()));
    }

    private static String escapeHtml(String text) { return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    private JPanel buildNavigationRail(boolean tls) {
        JPanel rail = new JPanel(new BorderLayout()); rail.setBackground(themeMode == ThemeMode.DARK ? new Color(0x15191D) : new Color(0xE9EEF2)); rail.setPreferredSize(new Dimension(64, 1));
        JPanel top = new JPanel(); top.setOpaque(false); top.setBorder(new EmptyBorder(14, 8, 8, 8)); top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        SynqLogo logo = new SynqLogo(34); logo.setAlignmentX(Component.CENTER_ALIGNMENT); top.add(logo); top.add(Box.createVerticalStrut(19));
        top.add(railButton("chats", "Chats", true, null)); top.add(Box.createVerticalStrut(8));
        top.add(railButton("teams", "Teams (rooms are not available yet)", false, e -> showUnavailable("Chat rooms"))); top.add(Box.createVerticalStrut(8));
        top.add(railButton("contacts", "Contacts and recipient selection", false, e -> showRecipientPicker()));
        rail.add(top, BorderLayout.NORTH);
        JPanel bottom = new JPanel(); bottom.setOpaque(false); bottom.setBorder(new EmptyBorder(8, 8, 14, 8)); bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.add(railButton("settings", "Settings", false, e -> showSettings(activeTls))); bottom.add(Box.createVerticalStrut(12));
        AvatarBadge avatar = new AvatarBadge(initials(currentUser), ACCENT_DARK, true, 40); avatar.setAlignmentX(Component.CENTER_ALIGNMENT); avatar.setToolTipText("Signed in as " + currentUser); bottom.add(avatar);
        rail.add(bottom, BorderLayout.SOUTH); return rail;
    }

    private JButton railButton(String icon, String tooltip, boolean active, ActionListener action) {
        JButton button = new GlyphButton(icon); button.setToolTipText(tooltip); button.setAlignmentX(Component.CENTER_ALIGNMENT); button.setPreferredSize(new Dimension(46, 46)); button.setMaximumSize(new Dimension(46, 46));
        if (active) ((GlyphButton) button).setActive(true); if (action != null) button.addActionListener(action); return button;
    }

    private JPanel buildConversationSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout()); sidebar.setBackground(SIDEBAR); sidebar.setPreferredSize(new Dimension(280, 1));
        everyone = new JCheckBox(); everyone.setSelected(everyoneMode); everyone.addActionListener(e -> {
            if (updatingRecipients) return;
            updatingRecipients = true; everyoneMode = everyone.isSelected(); chosenRecipientIds.clear();
            if (everyoneMode) for (String id : knownUsers.keySet()) if (!id.equals(selfId)) chosenRecipientIds.add(id);
            updateRecipientChecks(); updatingRecipients = false; activeConversationId = everyoneMode ? "*" : activeConversationId; selectionChanged(); renderRoster(); updateConversationHeader();
        });
        JPanel top = new JPanel(); top.setBackground(SIDEBAR); top.setBorder(new EmptyBorder(21, 18, 12, 18)); top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        JPanel heading = new JPanel(new BorderLayout()); heading.setOpaque(false); JLabel chats = new JLabel("Chats"); chats.setForeground(FG); chats.setFont(new Font("Segoe UI", Font.BOLD, 22)); heading.add(chats, BorderLayout.WEST);
        JButton compose = iconButton("compose", "New message"); compose.addActionListener(e -> showRecipientPicker()); heading.add(compose, BorderLayout.EAST); top.add(heading); top.add(Box.createVerticalStrut(15));
        JPanel search = new RoundedPanel(SURFACE, 12); search.setLayout(new BorderLayout(8, 0)); search.setBorder(new EmptyBorder(1, 11, 1, 11));
        search.add(new GlyphButton("search"), BorderLayout.WEST); rosterSearch = new JTextField(); rosterSearch.setOpaque(false); rosterSearch.setForeground(FG); rosterSearch.setCaretColor(FG); rosterSearch.setFont(new Font("Segoe UI", Font.PLAIN, 12)); rosterSearch.setBorder(null); rosterSearch.setToolTipText("Search chats and people"); search.add(rosterSearch, BorderLayout.CENTER); search.setPreferredSize(new Dimension(240, 38)); search.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38)); top.add(search);
        rosterSearch.setText(rosterFilter); rosterSearch.getDocument().addDocumentListener(new DocumentListener() { private void refresh() { rosterFilter = rosterSearch.getText().trim().toLowerCase(Locale.ROOT); renderRoster(); } public void insertUpdate(DocumentEvent e) { refresh(); } public void removeUpdate(DocumentEvent e) { refresh(); } public void changedUpdate(DocumentEvent e) { refresh(); } });
        top.add(Box.createVerticalStrut(15)); JLabel recent = new JLabel("RECENT CONVERSATIONS"); recent.setForeground(MUTED); recent.setFont(new Font("Segoe UI", Font.BOLD, 10)); top.add(recent); sidebar.add(top, BorderLayout.NORTH);
        roster = new JPanel(); roster.setOpaque(false); roster.setLayout(new BoxLayout(roster, BoxLayout.Y_AXIS)); conversationList = roster;
        JScrollPane listScroll = new JScrollPane(roster); listScroll.setBorder(null); listScroll.setOpaque(false); listScroll.getViewport().setOpaque(false); listScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); styleScrollBar(listScroll);
        JPanel middle = new JPanel(new BorderLayout()); middle.setBackground(SIDEBAR); middle.add(listScroll, BorderLayout.CENTER);
        JPanel teams = new JPanel(); teams.setBackground(SIDEBAR); teams.setBorder(new EmptyBorder(12, 16, 14, 16)); teams.setLayout(new BoxLayout(teams, BoxLayout.Y_AXIS));
        JPanel teamHeading = new JPanel(new BorderLayout()); teamHeading.setOpaque(false); JLabel teamLabel = new JLabel("TEAMS"); teamLabel.setForeground(MUTED); teamLabel.setFont(new Font("Segoe UI", Font.BOLD, 10)); teamHeading.add(teamLabel, BorderLayout.WEST);
        JButton addRoom = iconButton("plus", "Create room (not available yet)"); addRoom.setEnabled(false); addRoom.setToolTipText("Rooms require server-side support, which is not available yet"); teamHeading.add(addRoom, BorderLayout.EAST); teams.add(teamHeading); teams.add(Box.createVerticalStrut(8));
        JLabel noTeams = new JLabel("Rooms are not enabled on this server"); noTeams.setForeground(MUTED); noTeams.setFont(new Font("Segoe UI", Font.PLAIN, 11)); teams.add(noTeams); middle.add(teams, BorderLayout.SOUTH); sidebar.add(middle, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout(9, 0)); footer.setBackground(themeMode == ThemeMode.DARK ? new Color(0x171C20) : new Color(0xF1F4F6)); footer.setBorder(new EmptyBorder(12, 16, 12, 16));
        AvatarBadge meAvatar = new AvatarBadge(initials(currentUser), ACCENT_DARK, true, 34);
        JPanel meText = new JPanel(); meText.setOpaque(false); meText.setLayout(new BoxLayout(meText, BoxLayout.Y_AXIS)); JLabel me = new JLabel(currentUser); me.setForeground(FG); me.setFont(new Font("Segoe UI", Font.BOLD, 12)); JLabel online = new JLabel("Online"); online.setForeground(MUTED); online.setFont(new Font("Segoe UI", Font.PLAIN, 10)); meText.add(me); meText.add(online); footer.add(meAvatar, BorderLayout.WEST); footer.add(meText, BorderLayout.CENTER); sidebar.add(footer, BorderLayout.SOUTH);
        return sidebar;
    }

    private void showRecipientPicker() {
        if (frame == null || everyone == null) return;
        JDialog dialog = new JDialog(frame, "Choose recipients", true); JPanel body = new JPanel(new BorderLayout(8, 12)); body.setBackground(BG); body.setBorder(new EmptyBorder(18, 20, 18, 20));
        JLabel heading = new JLabel("Start a conversation"); heading.setForeground(FG); heading.setFont(new Font("Segoe UI", Font.BOLD, 17)); body.add(heading, BorderLayout.NORTH);
        JPanel choices = new JPanel(); choices.setBackground(SIDEBAR); choices.setLayout(new BoxLayout(choices, BoxLayout.Y_AXIS));
        JCheckBox all = new JCheckBox("Everyone"); all.setOpaque(false); all.setForeground(FG); all.setFont(new Font("Segoe UI", Font.BOLD, 13)); all.setSelected(everyone.isSelected()); all.setBorder(new EmptyBorder(8, 8, 8, 8));
        ActionListener allListener = e -> { if (all.isSelected()) for (JCheckBox check : recipientChecks.values()) check.setSelected(false); }; all.addActionListener(allListener); choices.add(all);
        Map<JCheckBox, ActionListener> pickerListeners = new LinkedHashMap<>();
        for (Map.Entry<String, String> item : knownUsers.entrySet()) { if (item.getKey().equals(selfId)) continue; JCheckBox check = recipientChecks.get(item.getKey()); if (check == null) { ensureRecipientCheck(item.getKey(), item.getValue()); check = recipientChecks.get(item.getKey()); } check.setSelected(everyone.isSelected() || chosenRecipientIds.contains(item.getKey())); check.setText(item.getValue()); check.setOpaque(false); check.setForeground(FG); check.setBorder(new EmptyBorder(7, 8, 7, 8)); JCheckBox option = check; ActionListener clearAll = e -> { if (option.isSelected()) all.setSelected(false); }; option.addActionListener(clearAll); pickerListeners.put(option, clearAll); choices.add(option); }
        JScrollPane scroll = new JScrollPane(choices); scroll.setBorder(BorderFactory.createLineBorder(borderColor())); scroll.setPreferredSize(new Dimension(300, 240)); styleScrollBar(scroll); body.add(scroll, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); actions.setOpaque(false); JButton cancel = smallButton("Cancel"); JButton start = button("Start chat"); cancel.addActionListener(e -> dialog.dispose()); start.addActionListener(e -> { updatingRecipients = true; everyone.setSelected(all.isSelected()); everyoneMode = all.isSelected(); chosenRecipientIds.clear(); for (Map.Entry<String, JCheckBox> entry : recipientChecks.entrySet()) if (!entry.getKey().equals(selfId) && entry.getValue().isSelected()) chosenRecipientIds.add(entry.getKey()); updateRecipientChecks(); updatingRecipients = false; activeConversationId = everyoneMode ? "*" : chosenRecipientIds.size() == 1 ? chosenRecipientIds.iterator().next() : "multi"; selectionChanged(); renderRoster(); updateConversationHeader(); dialog.dispose(); }); actions.add(cancel); actions.add(start); body.add(actions, BorderLayout.SOUTH);
        dialog.setContentPane(body); dialog.pack(); dialog.setSize(380, 390); dialog.setLocationRelativeTo(frame); dialog.setVisible(true); all.removeActionListener(allListener); pickerListeners.forEach(JCheckBox::removeActionListener); updateRecipientChecks();
    }

    private void ensureRecipientCheck(String id, String name) {
        JCheckBox check = recipientChecks.get(id); if (check != null) return;
        check = new JCheckBox(name); check.setFocusPainted(false); check.setOpaque(false); check.setForeground(FG); check.setFont(new Font("Segoe UI", Font.PLAIN, 12)); check.setBorder(new EmptyBorder(7, 9, 7, 9));
        recipientChecks.put(id, check);
    }

    private void updateRecipientChecks() { recipientChecks.forEach((id, check) -> check.setSelected(!id.equals(selfId) && (everyone.isSelected() || chosenRecipientIds.contains(id)))); }

    private void showUnavailable(String feature) { JOptionPane.showMessageDialog(frame, feature + " are not available in the current server protocol.", "Feature unavailable", JOptionPane.INFORMATION_MESSAGE); }

    private void showChat(boolean tls) {
        activeTls = tls;
        JPanel app = new JPanel(new BorderLayout()); appRoot = app; app.setBackground(BG);
        JPanel navigationRail = buildNavigationRail(tls);
        JPanel left = buildConversationSidebar();
        JPanel navigationAndChats = new JPanel(new BorderLayout()); navigationAndChats.add(navigationRail, BorderLayout.WEST); navigationAndChats.add(left, BorderLayout.CENTER); app.add(navigationAndChats, BorderLayout.WEST);

        JPanel conversation = new JPanel(new BorderLayout()); conversation.setBackground(BG);
        JPanel header = new JPanel(new BorderLayout(12, 0)); header.setBackground(SIDEBAR); header.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, borderColor()));
        JPanel identity = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 10)); identity.setOpaque(false);
        AvatarBadge headerAvatar = new AvatarBadge("S", ACCENT_DARK, true, 40);
        JPanel titleBox = new JPanel(); titleBox.setOpaque(false); titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        conversationTitle = new JLabel("Everyone"); conversationTitle.setForeground(FG); conversationTitle.setFont(new Font("Segoe UI", Font.BOLD, 15));
        conversationSubtitle = new JLabel("Broadcast conversation"); conversationSubtitle.setForeground(MUTED); conversationSubtitle.setFont(new Font("Segoe UI", Font.PLAIN, 11)); titleBox.add(conversationTitle); titleBox.add(Box.createVerticalStrut(4)); titleBox.add(conversationSubtitle); identity.add(headerAvatar); identity.add(titleBox); header.add(identity, BorderLayout.WEST);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0)); actions.setOpaque(false);
        networkStatusLabel = new JLabel(tls ? "●  TLS · UDP measuring" : "●  TCP · UDP measuring"); networkStatusLabel.setForeground(tls ? new Color(89, 207, 157) : ACCENT); networkStatusLabel.setFont(new Font("Segoe UI", Font.BOLD, 10));
        if (tls) networkStatusLabel.setToolTipText(negotiatedTlsVersion + " · " + negotiatedTlsCipher);
        JButton searchConversation = iconButton("search", "Search people"); searchConversation.addActionListener(e -> rosterSearch.requestFocusInWindow());
        detailsToggle = iconButton("details", "Show or hide details"); detailsToggle.addActionListener(e -> { detailsExpanded = !detailsExpanded; updateDetailsVisibility(); });
        JButton settings = iconButton("settings", "Settings"); settings.addActionListener(e -> showSettings(tls));
        JButton disconnect = smallButton("Disconnect"); disconnect.addActionListener(e -> { disconnect(); frame.dispose(); showConnect(); }); actions.setBorder(new EmptyBorder(0, 8, 0, 16)); actions.add(networkStatusLabel); actions.add(searchConversation); actions.add(detailsToggle); actions.add(settings);
        if (sessionToken != null) { // M2 + M5: the server checks the ADMIN role; the button is shown to everyone so the refusal can be demonstrated
            JButton announce = smallButton("Announce"); announce.setToolTipText("Multicast a notice to every SYNQ client on the LAN (admin role required; you are " + sessionRole + ")");
            announce.addActionListener(e -> promptAnnouncement()); actions.add(announce);
        }
        actions.add(disconnect); header.add(actions, BorderLayout.EAST);
        lanBanner = new JPanel(new BorderLayout(10, 0)); lanBanner.setBackground(new Color(0x5A4A12)); lanBanner.setBorder(new EmptyBorder(8, 16, 8, 12)); lanBanner.setVisible(false);
        lanBannerText = new JLabel(" "); lanBannerText.setForeground(new Color(0xFFF3C4)); lanBannerText.setFont(new Font("Segoe UI", Font.PLAIN, 12)); lanBanner.add(lanBannerText, BorderLayout.CENTER);
        JButton dismiss = smallButton("Dismiss"); dismiss.addActionListener(e -> lanBanner.setVisible(false)); lanBanner.add(dismiss, BorderLayout.EAST);
        JPanel north = new JPanel(new BorderLayout()); north.add(header, BorderLayout.NORTH); north.add(lanBanner, BorderLayout.SOUTH); conversation.add(north, BorderLayout.NORTH);
        messages = new ScrollableColumn(BG); messages.setLayout(new BoxLayout(messages, BoxLayout.Y_AXIS)); messages.setBorder(new EmptyBorder(18, 24, 18, 24));
        messageScroll = new JScrollPane(messages); messageScroll.setBorder(null); messageScroll.getViewport().setBackground(BG); messageScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); messageScroll.getVerticalScrollBar().setUnitIncrement(16); styleScrollBar(messageScroll); conversation.add(messageScroll, BorderLayout.CENTER);
        JPanel composer = new JPanel(new BorderLayout(8, 7)); composer.setBackground(BG); composer.setBorder(new EmptyBorder(10, 18, 15, 18));
        JPanel composerInfo = new JPanel(); composerInfo.setOpaque(false); composerInfo.setLayout(new BoxLayout(composerInfo, BoxLayout.Y_AXIS));
        recipientHint = new JLabel("Sending to everyone"); recipientHint.setForeground(MUTED); recipientHint.setFont(new Font("SansSerif", Font.PLAIN, 10));
        typingIndicator = new JLabel(" "); typingIndicator.setForeground(ACCENT); typingIndicator.setFont(new Font("SansSerif", Font.ITALIC, 11));
        composerInfo.add(recipientHint); composerInfo.add(Box.createVerticalStrut(4)); composerInfo.add(typingIndicator); composer.add(composerInfo, BorderLayout.NORTH);
        JPanel composeRow = new JPanel(new BorderLayout(8, 0)); composeRow.setOpaque(false);
        input = new JTextArea(1, 30); input.setLineWrap(true); input.setWrapStyleWord(true); input.setBackground(SURFACE); input.setForeground(FG); input.setCaretColor(FG); input.setFont(new Font("Segoe UI", Font.PLAIN, 13)); input.setBorder(new EmptyBorder(11, 8, 11, 8)); input.setToolTipText("Enter to send · Shift+Enter for a new line");
        JScrollPane inputScroll = new JScrollPane(input); inputScroll.setBorder(null); inputScroll.setOpaque(false); inputScroll.getViewport().setOpaque(false); inputScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); inputScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER); inputScroll.setPreferredSize(new Dimension(100, 46));
        JPanel composeSurface = new RoundedPanel(SURFACE, 20); composeSurface.setLayout(new BorderLayout(8, 0)); composeSurface.setBorder(new EmptyBorder(3, 12, 3, 8));
        JButton attach = iconButton("attach", "Attachments need the integrated server (default `server` mode)"); attach.setEnabled(transferClient != null);
        if (transferClient != null) { attach.setToolTipText("Send files (max 20 MB each) to the selected person over the TCP file service, port " + transferClient.port()); attach.addActionListener(e -> chooseFilesToSend()); }
        JButton emoji = iconButton("emoji", "Insert an emoji"); emoji.addActionListener(e -> showEmojiPicker(emoji));
        JButton voice = iconButton("mic", "Voice messages unavailable with the current server protocol"); voice.setEnabled(false);
        JButton send = new SendButton(); send.setToolTipText("Send message");
        composeSurface.add(attach, BorderLayout.WEST); composeSurface.add(inputScroll, BorderLayout.CENTER);
        JPanel composeActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0)); composeActions.setOpaque(false); composeActions.add(emoji); composeActions.add(voice); composeActions.add(send); composeSurface.add(composeActions, BorderLayout.EAST);
        composeRow.add(composeSurface, BorderLayout.CENTER); composer.add(composeRow, BorderLayout.CENTER); conversation.add(composer, BorderLayout.SOUTH);
        send.addActionListener(e -> sendChat());
        input.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "send-message"); input.getActionMap().put("send-message", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { sendChat(); } });
        input.getInputMap().put(KeyStroke.getKeyStroke("shift ENTER"), "insert-break"); input.getActionMap().put("insert-break", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { input.insert("\n", input.getCaretPosition()); } });
        input.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { typingActivity(); }
            @Override public void removeUpdate(DocumentEvent e) { typingActivity(); }
            @Override public void changedUpdate(DocumentEvent e) { typingActivity(); }
        });
        input.getDocument().addDocumentListener(new DocumentListener() {
            private void resizeComposer() { int lines = Math.min(4, Math.max(1, input.getLineCount())); inputScroll.setPreferredSize(new Dimension(100, Math.max(46, lines * 21 + 22))); composeSurface.revalidate(); }
            @Override public void insertUpdate(DocumentEvent e) { resizeComposer(); }
            @Override public void removeUpdate(DocumentEvent e) { resizeComposer(); }
            @Override public void changedUpdate(DocumentEvent e) { resizeComposer(); }
        });
        typingIdleTimer = new javax.swing.Timer(2000, e -> stopTyping()); typingIdleTimer.setRepeats(false);
        typingExpiryTimer = new javax.swing.Timer(1000, e -> expireTypingIndicators()); typingExpiryTimer.start();
        detailsPanel = buildDetailsPanel(tls); app.add(conversation, BorderLayout.CENTER); app.add(detailsPanel, BorderLayout.EAST);
        frame.setTitle("SYNQ | Your messages"); frame.setContentPane(app); frame.setSize(1280, 720); frame.setMinimumSize(new Dimension(820, 560)); frame.setLocationRelativeTo(null);
        frame.addComponentListener(new ComponentAdapter() { @Override public void componentResized(ComponentEvent e) { if (frame != null && detailsPanel != null) updateDetailsVisibility(); } });
        frame.setVisible(true); updateDetailsVisibility();
        if (!knownUsers.isEmpty()) { renderRoster(); selectionChanged(); }
        input.requestFocusInWindow();
    }

    private void readLoop() {
        FrameReader reader = new FrameReader(in); // keeps partial frames across read timeouts
        boolean probeOutstanding = false;
        long probeNumber = 0;
        try {
            while (connected) {
                String incoming;
                try {
                    incoming = reader.read();
                } catch (SocketTimeoutException quiet) {
                    // M1: no bytes for READ_TIMEOUT_MILLIS. Probe once; if the next period is silent too, the server is gone.
                    if (probeOutstanding) throw new SocketTimeoutException("Read timed out: no answer to " + Frames.TCP_PING + " within " + (READ_TIMEOUT_MILLIS / 1000) + " s");
                    probeOutstanding = true;
                    System.out.println("TCP read timeout after " + READ_TIMEOUT_MILLIS + " ms: sending " + Frames.TCP_PING);
                    sendAsync(Frames.TCP_PING + "\t" + (++probeNumber));
                    continue;
                }
                probeOutstanding = false; // any frame proves the connection is alive
                String[] fields = Protocol.fields(incoming);
                SwingUtilities.invokeLater(() -> {
                    switch (fields[0]) {
                        case "IDENTITY" -> selfId = fields[1];
                        case "CHAT" -> receiveMessage(fields);
                        case "NOTICE" -> addNotice(Protocol.dec(fields[1]));
                        case "USERS" -> updateRoster(fields);
                        case "TYPING_START" -> {
                            if (!fields[1].equals(selfId)) {
                                boolean broadcastTyping = fields.length > 3 && fields[3].equals("*"); Set<String> audience = new HashSet<>(); audience.add(fields[1]);
                                if (!broadcastTyping) for (int i = 3; i < fields.length; i++) audience.add(fields[i]);
                                typingUsers.put(fields[1], new TypingUser(Protocol.dec(fields[2]), System.currentTimeMillis(), Set.copyOf(audience), broadcastTyping)); refreshTypingLabel();
                            }
                        }
                        case "TYPING_STOP" -> { typingUsers.remove(fields[1]); refreshTypingLabel(); }
                        case "MESSAGE_ACCEPTED" -> { } // superseded by the ✓ / ✓✓ receipt marks
                        case Frames.DELIVERED -> { receipts.delivered(fields[1], Integer.parseInt(fields[2])); renderHistory(true); }
                        case Frames.READ -> { if (fields.length > 2) { receipts.read(fields[1], fields[2]); renderHistory(true); } }
                        case Frames.TCP_PONG -> System.out.println("TCP_PONG received: connection is alive");
                        case Frames.FILE_OFFER -> receiveFileOffer(fields);
                        case "HEARTBEAT_ACK" -> { }
                        case "ERROR" -> {
                            String error = Protocol.dec(fields[1]); addNotice("Error: " + error);
                            if (error.startsWith("Only admins")) JOptionPane.showMessageDialog(frame, error + " (your role: " + sessionRole + ")", "Not allowed", JOptionPane.WARNING_MESSAGE);
                        }
                    }
                });
            }
        } catch (Exception ex) {
            String reason = ConnectionErrors.describe(ex, connectedHost, connectedPort);
            System.err.println("Connection ended: " + ex + " -> " + reason);
            SwingUtilities.invokeLater(() -> {
                if (messages != null && connected) {
                    disconnect();
                    if (frame != null && frame.isDisplayable()) {
                        frame.dispose(); showConnect(); status.setText("  ●  Connection lost. Connect again when the server is back."); status.setForeground(new Color(0xE6B85C));
                        JOptionPane.showMessageDialog(frame, reason, "Connection lost", JOptionPane.WARNING_MESSAGE);
                    }
                }
            });
        }
    }

    // ---------- M3: file transfers (Callable + Future on the client's own ExecutorService) ----------

    private void chooseFilesToSend() {
        Set<String> selected = selectedRecipientIds();
        if (transferClient == null) return;
        if (everyone.isSelected() || selected.size() != 1) { JOptionPane.showMessageDialog(frame, "Select exactly one person in the sidebar to send files to.", "Send files", JOptionPane.INFORMATION_MESSAGE); return; }
        String recipientId = selected.iterator().next(), recipientName = knownUsers.getOrDefault(recipientId, "recipient");
        JFileChooser chooser = new JFileChooser(); chooser.setMultiSelectionEnabled(true); chooser.setDialogTitle("Send files to " + recipientName + " (max 20 MB each)");
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        List<String> refused = new ArrayList<>();
        for (File file : chooser.getSelectedFiles()) {
            try { transferWindow().track(transferClient.upload(file.toPath(), recipientId, recipientName)); } // returns at once; the upload runs on a pool thread
            catch (IllegalArgumentException | IOException ex) { refused.add(ex.getMessage()); }
        }
        if (!refused.isEmpty()) JOptionPane.showMessageDialog(frame, String.join("\n", refused), "Not sent", JOptionPane.WARNING_MESSAGE);
    }

    private void receiveFileOffer(String[] fields) {
        if (transferClient == null || fields.length != 7) return;
        String transferId = fields[1], senderName = Protocol.dec(fields[3]), fileName = Protocol.dec(fields[4]), sha = fields[6];
        long size = Long.parseLong(fields[5]);
        addNotice(String.format("%s is sending you %s (%.1f MB) - downloading and checking SHA-256", senderName, fileName, size / 1048576.0));
        transferWindow().track(transferClient.download(transferId, fileName, size, sha, senderName));
    }

    private TransferWindow transferWindow() {
        if (transferWindow == null) transferWindow = new TransferWindow(frame, this::addNotice);
        return transferWindow;
    }

    /** M1: tells the server which received messages are now on screen (READ receipt), once per message. */
    private void acknowledgeVisibleMessages() {
        if (!connected || frame == null || !frame.isActive() || everyone == null || selfId.isEmpty()) return;
        for (ChatMessage message : history.forSelection(selfId, selectedRecipientIds(), everyone.isSelected())) {
            if (message.direction() == ChatMessage.Direction.RECEIVED && readReceiptsSent.add(message.messageId())) {
                sendAsync(Frames.READ + "\t" + message.messageId());
            }
        }
    }

    private void receiveMessage(String[] fields) {
        String messageId = fields[1], senderId = fields[2], senderName = Protocol.dec(fields[3]);
        long timestamp = Long.parseLong(fields[4]); String text = Protocol.dec(fields[5]); boolean broadcast = fields.length > 6 && fields[6].equals("*");
        Set<String> recipients = new LinkedHashSet<>(); if (!broadcast) for (int i = 6; i < fields.length; i++) recipients.add(fields[i]);
        ChatMessage.Direction direction = senderId.equals(selfId) ? ChatMessage.Direction.SENT : ChatMessage.Direction.RECEIVED;
        if (history.add(new ChatMessage(messageId, senderId, senderName, recipients, broadcast, text, timestamp, direction))) { renderHistory(true); renderRoster(); }
    }

    private void renderHistory(boolean scrollIfAtBottom) {
        if (messages == null || selfId.isEmpty()) return;
        boolean atBottom = isAtBottom(); messages.removeAll();
        List<ChatMessage> visible = history.forSelection(selfId, selectedRecipientIds(), everyone.isSelected());
        if (visible.isEmpty()) { messages.add(Box.createVerticalGlue()); messages.add(buildEmptyState()); messages.add(Box.createVerticalGlue()); }
        else for (ChatMessage message : visible) addMessageBubble(message);
        messages.revalidate(); messages.repaint();
        if (!scrollIfAtBottom || atBottom) scrollToBottom();
        acknowledgeVisibleMessages();
    }

    private JPanel buildEmptyState() {
        JPanel state = new JPanel(); state.setOpaque(false); state.setLayout(new BoxLayout(state, BoxLayout.Y_AXIS)); state.setAlignmentX(Component.CENTER_ALIGNMENT);
        SynqLogo mark = new SynqLogo(62); mark.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel title = new JLabel("Your conversations start here"); title.setForeground(FG); title.setFont(new Font("Segoe UI", Font.BOLD, 19)); title.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel description = new JLabel("Select a chat or start a new conversation."); description.setForeground(MUTED); description.setFont(new Font("Segoe UI", Font.PLAIN, 13)); description.setAlignmentX(Component.CENTER_ALIGNMENT);
        state.add(mark); state.add(Box.createVerticalStrut(18)); state.add(title); state.add(Box.createVerticalStrut(7)); state.add(description); state.setMaximumSize(new Dimension(Integer.MAX_VALUE, 180)); return state;
    }

    private boolean isAtBottom() {
        if (messageScroll == null) return true;
        JScrollBar bar = messageScroll.getVerticalScrollBar(); return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 40;
    }
    private void scrollToBottom() { SwingUtilities.invokeLater(() -> { if (messageScroll != null) { JScrollBar bar = messageScroll.getVerticalScrollBar(); bar.setValue(bar.getMaximum()); } }); }

    private void addMessageBubble(ChatMessage message) {
        boolean own = message.direction() == ChatMessage.Direction.SENT;
        JPanel bubble = new RoundedPanel(own ? ACCENT_DARK : SURFACE_2, 16); bubble.setLayout(new BoxLayout(bubble, BoxLayout.Y_AXIS)); bubble.setBorder(new EmptyBorder(9, 12, 7, 12));
        JLabel name = new JLabel(own ? "You" : message.senderName()); name.setForeground(own ? OWN_META : INCOMING_NAME); name.setFont(new Font("SansSerif", Font.BOLD, 11)); bubble.add(name);
        String audience = own ? describeAudience(message) : "";
        if (!audience.isEmpty()) { JLabel to = new JLabel(audience); to.setForeground(OWN_META); to.setFont(new Font("SansSerif", Font.PLAIN, 9)); bubble.add(Box.createVerticalStrut(2)); bubble.add(to); }
        JTextArea body = new JTextArea(message.text()); body.setEditable(false); body.setLineWrap(true); body.setWrapStyleWord(true); body.setOpaque(false); body.setForeground(own ? Color.WHITE : FG); body.setFont(new Font("SansSerif", Font.PLAIN, 13)); body.setColumns(38); body.setBorder(null);
        JLabel stamp = new JLabel(new SimpleDateFormat("HH:mm").format(new Date(message.timestamp()))); stamp.setForeground(OWN_META); stamp.setFont(new Font("SansSerif", Font.PLAIN, 9)); stamp.setAlignmentX(Component.RIGHT_ALIGNMENT);
        bubble.add(Box.createVerticalStrut(4)); bubble.add(body); bubble.add(Box.createVerticalStrut(3));
        if (own) bubble.add(receiptRow(message, stamp)); else bubble.add(stamp);
        Dimension pref = bubble.getPreferredSize(); bubble.setMaximumSize(new Dimension(Math.min(500, Math.max(210, pref.width)), pref.height));
        JPanel row = new JPanel(new FlowLayout(own ? FlowLayout.RIGHT : FlowLayout.LEFT, 0, 4)); row.setBackground(BG); row.add(bubble); row.setAlignmentX(Component.LEFT_ALIGNMENT); messages.add(row); messages.add(Box.createVerticalStrut(3));
    }

    /** M1: time stamp followed by • (sent), ✓ (delivered) or ✓✓ (read by every recipient). */
    private JPanel receiptRow(ChatMessage message, JLabel stamp) {
        ReceiptBook.Status state = receipts.status(message.messageId());
        Font symbols = new Font("Segoe UI Symbol", Font.BOLD, 11);
        String text = ReceiptBook.mark(state);
        if (symbols.canDisplayUpTo(text) != -1) { symbols = new Font("Dialog", Font.BOLD, 11); if (symbols.canDisplayUpTo(text) != -1) text = state == ReceiptBook.Status.READ ? "vv" : state == ReceiptBook.Status.DELIVERED ? "v" : "."; }
        JLabel mark = new JLabel(text); mark.setFont(symbols);
        mark.setForeground(state == ReceiptBook.Status.READ ? new Color(0x4FC3F7) : OWN_META);
        JPanel row = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0)); row.setOpaque(false); row.setAlignmentX(Component.RIGHT_ALIGNMENT);
        row.setToolTipText(receipts.describe(message.messageId())); mark.setToolTipText(row.getToolTipText());
        row.add(stamp); row.add(mark); row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    private String describeAudience(ChatMessage message) {
        if (message.broadcast()) return "To everyone";
        if (message.recipientIds().size() == 1) return "Direct message";
        return "Group message to " + message.recipientIds().size() + " people";
    }

    private void addNotice(String text) {
        if (messages == null) return;
        boolean atBottom = isAtBottom(); JLabel notice = new JLabel(text); notice.setForeground(MUTED); notice.setFont(new Font("SansSerif", Font.ITALIC, 11));
        JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER)); row.setBackground(BG); row.add(notice); row.setAlignmentX(Component.LEFT_ALIGNMENT); messages.add(row); messages.revalidate(); messages.repaint(); if (atBottom) scrollToBottom();
    }

    private void updateRoster(String[] fields) {
        knownUsers.clear(); awayUsers.clear();
        // USERS = (id name status)*; status (M2) is online|away
        int stride = fields.length > 3 && (fields[3].equals("online") || fields[3].equals("away")) ? 3 : 2;
        for (int i = 1; i + 1 < fields.length; i += stride) { knownUsers.put(fields[i], Protocol.dec(fields[i + 1])); if (stride == 3 && i + 2 < fields.length && fields[i + 2].equals("away")) awayUsers.add(fields[i]); }
        chosenRecipientIds.retainAll(knownUsers.keySet()); if (everyone != null) everyoneMode = everyone.isSelected(); renderRoster(); if (onlineCount != null) onlineCount.setText(knownUsers.size() + " online"); selectionChanged();
    }

    private void renderRoster() {
        if (roster == null || everyone == null) return;
        roster.removeAll(); recipientChecks.keySet().retainAll(knownUsers.keySet());
        boolean showAll = rosterFilter.isEmpty() || "everyone".contains(rosterFilter) || "broadcast".contains(rosterFilter);
        if (showAll) addConversationRow("*", "Everyone", latestPreview("*"), true, "broadcast");
        for (Map.Entry<String, String> item : knownUsers.entrySet()) {
            String id = item.getKey(), name = item.getValue(); if (id.equals(selfId)) continue;
            ensureRecipientCheck(id, name);
            if (rosterFilter.isEmpty() || name.toLowerCase(Locale.ROOT).contains(rosterFilter)) addConversationRow(id, name, (awayUsers.contains(id) ? "Away · " : "") + latestPreview(id), false, id.equals(activeConversationId) ? "person-active" : "person");
        }
        updateRecipientChecks();
        roster.revalidate(); roster.repaint(); updateConversationHeader();
    }

    private void addConversationRow(String id, String name, String preview, boolean broadcast, String style) {
        ConversationRow row = new ConversationRow(name, preview, broadcast ? "S" : initials(name), style.equals("broadcast") ? everyoneMode : id.equals(activeConversationId), !broadcast && !awayUsers.contains(id));
        bindConversationClick(row, id);
        row.setAlignmentX(Component.LEFT_ALIGNMENT); roster.add(row);
    }

    private void bindConversationClick(Component component, String id) {
        component.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        component.addMouseListener(new MouseAdapter() { @Override public void mouseClicked(MouseEvent e) { selectConversation(id); } });
        if (component instanceof Container container) for (Component child : container.getComponents()) bindConversationClick(child, id);
    }

    private String latestPreview(String id) {
        List<ChatMessage> all = new ArrayList<>(history.snapshot()); Collections.reverse(all); // snapshot() is unmodifiable
        for (ChatMessage message : all) {
            if (id.equals("*")) { if (message.broadcast()) return clip(message.text()); }
            else if (!message.broadcast() && message.audienceIds().contains(selfId) && message.audienceIds().contains(id) && message.audienceIds().size() == 2) return clip((message.direction() == ChatMessage.Direction.SENT ? "You: " : "") + message.text());
        }
        return id.equals("*") ? "Broadcast to everyone" : "Start a conversation";
    }

    private static String clip(String text) { return text.length() > 36 ? text.substring(0, 33) + "..." : text; }

    private void selectConversation(String id) {
        activeConversationId = id; updatingRecipients = true; chosenRecipientIds.clear(); everyone.setSelected(id.equals("*")); everyoneMode = id.equals("*");
        if (!id.equals("*")) chosenRecipientIds.add(id); updateRecipientChecks(); updatingRecipients = false;
        selectionChanged(); renderRoster(); updateConversationHeader();
    }

    private void updateConversationHeader() {
        if (conversationTitle == null || conversationSubtitle == null) return;
        Set<String> selected = selectedRecipientIds();
        if (everyone != null && everyone.isSelected()) { conversationTitle.setText("Everyone"); conversationSubtitle.setText(knownUsers.size() + " people · Broadcast conversation"); }
        else if (selected.size() == 1) { String id = selected.iterator().next(); conversationTitle.setText(knownUsers.getOrDefault(id, "Conversation")); conversationSubtitle.setText((awayUsers.contains(id) ? "Away (no UDP heartbeat for 10 s)" : "Online") + " · Direct message"); }
        else if (!selected.isEmpty()) { conversationTitle.setText("Group message"); conversationSubtitle.setText(selected.size() + " recipients · Selective delivery"); }
        else { conversationTitle.setText("Your messages"); conversationSubtitle.setText("Select a chat or start a new conversation"); }
    }

    private Set<String> selectedRecipientIds() {
        Set<String> ids = new TreeSet<>(); for (Map.Entry<String, JCheckBox> entry : recipientChecks.entrySet()) if (!entry.getKey().equals(selfId) && entry.getValue().isSelected()) ids.add(entry.getKey()); return ids;
    }
    private void selectionChanged() {
        if (recipientHint == null) return;
        Set<String> ids = selectedRecipientIds(); everyoneMode = everyone.isSelected(); chosenRecipientIds.clear(); chosenRecipientIds.addAll(ids);
        if (everyone.isSelected()) recipientHint.setText("To everyone");
        else if (ids.isEmpty()) recipientHint.setText("Choose at least one person from the sidebar");
        else {
            List<String> names = ids.stream().map(id -> recipientChecks.get(id).getText()).toList();
            String audience = names.size() <= 3 ? String.join(", ", names) : names.get(0) + ", " + names.get(1) + " +" + (names.size() - 2);
            recipientHint.setText("To " + audience);
        }
        renderHistory(false); refreshTypingLabel(); if (localTyping) refreshTypingRecipients(); renderDetails();
    }

    private void typingActivity() {
        if (!connected || input == null) return;
        if (input.getText().isBlank()) { stopTyping(); return; }
        if (!localTyping) { localTyping = true; refreshTypingRecipients(); }
        typingIdleTimer.restart();
    }
    private void refreshTypingRecipients() {
        if (!localTyping) return;
        Set<String> ids = selectedRecipientIds();
        if (!everyone.isSelected() && ids.isEmpty()) { stopTyping(); return; }
        StringBuilder frame = new StringBuilder("TYPING_START");
        if (everyone.isSelected()) frame.append("\t*"); else for (String id : ids) frame.append('\t').append(id);
        sendAsync(frame.toString());
    }
    private void stopTyping() {
        if (typingIdleTimer != null) typingIdleTimer.stop();
        if (localTyping) { localTyping = false; sendAsync("TYPING_STOP"); }
    }
    private void expireTypingIndicators() {
        long cutoff = System.currentTimeMillis() - 6000; boolean changed = typingUsers.values().removeIf(user -> user.lastUpdate() < cutoff); if (changed) refreshTypingLabel();
    }
    private void refreshTypingLabel() {
        if (typingIndicator == null) return;
        Set<String> selectedAudience = selectedRecipientIds(); selectedAudience.add(selfId);
        List<String> names = typingUsers.values().stream()
                .filter(user -> user.broadcast() ? everyone.isSelected() : !everyone.isSelected() && user.audienceIds().equals(selectedAudience))
                .map(TypingUser::name).distinct().toList();
        if (names.isEmpty()) typingIndicator.setText(" ");
        else if (names.size() == 1) typingIndicator.setText(names.get(0) + " is typing...");
        else if (names.size() == 2) typingIndicator.setText(names.get(0) + " and " + names.get(1) + " are typing...");
        else typingIndicator.setText(names.get(0) + ", " + names.get(1) + " and " + (names.size() - 2) + " others are typing...");
    }

    private void showSettings(boolean tls) {
        JDialog dialog = new JDialog(frame, "SYNQ Settings", true); dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel content = new JPanel(); content.setBackground(BG); content.setBorder(new EmptyBorder(22, 24, 22, 24)); content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Appearance"); title.setForeground(FG); title.setFont(new Font("SansSerif", Font.BOLD, 18));
        JLabel hint = new JLabel("Choose a theme. Your choice is saved on this computer."); hint.setForeground(MUTED); hint.setFont(new Font("SansSerif", Font.PLAIN, 12));
        JComboBox<String> choice = new JComboBox<>(new String[]{"Dark", "Light"}); choice.setSelectedItem(themeMode == ThemeMode.DARK ? "Dark" : "Light");
        choice.setBackground(SURFACE); choice.setForeground(FG);
        JButton apply = button("Apply"); apply.addActionListener(e -> {
            String draft = input == null ? "" : input.getText();
            themeMode = "Light".equals(choice.getSelectedItem()) ? ThemeMode.LIGHT : ThemeMode.DARK; preferences.put("theme", themeMode.name()); applyPalette();
            if (typingIdleTimer != null) typingIdleTimer.stop(); if (typingExpiryTimer != null) typingExpiryTimer.stop(); dialog.dispose(); showChat(tls); input.setText(draft);
        });
        content.add(title); content.add(Box.createVerticalStrut(7)); content.add(hint); content.add(Box.createVerticalStrut(18)); choice.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38)); content.add(choice); content.add(Box.createVerticalStrut(18)); apply.setAlignmentX(Component.LEFT_ALIGNMENT); content.add(apply);
        dialog.setContentPane(content); dialog.pack(); dialog.setSize(420, 230); dialog.setLocationRelativeTo(frame); dialog.setVisible(true);
    }

    private JPanel buildDetailsPanel(boolean tls) {
        JPanel panel = new JPanel(new BorderLayout()); panel.setBackground(SIDEBAR); panel.setPreferredSize(new Dimension(260, 1));
        JPanel content = new JPanel(); content.setBackground(SIDEBAR); content.setBorder(new EmptyBorder(22, 20, 20, 20)); content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        JLabel section = new JLabel("PROFILE & CHAT DETAILS"); section.setForeground(MUTED); section.setFont(new Font("Segoe UI", Font.BOLD, 10)); section.setAlignmentX(Component.LEFT_ALIGNMENT);
        AvatarBadge avatar = new AvatarBadge(initials(currentUser), ACCENT_DARK, true, 72); avatar.setAlignmentX(Component.LEFT_ALIGNMENT);
        detailName = new JLabel(currentUser); detailName.setForeground(FG); detailName.setFont(new Font("Segoe UI", Font.BOLD, 17)); detailName.setAlignmentX(Component.LEFT_ALIGNMENT);
        detailStatus = new JLabel("●  Online"); detailStatus.setForeground(new Color(89, 207, 157)); detailStatus.setFont(new Font("Segoe UI", Font.PLAIN, 12)); detailStatus.setAlignmentX(Component.LEFT_ALIGNMENT);
        detailAbout = new JLabel("SYNQ LAN conversation"); detailAbout.setForeground(MUTED); detailAbout.setFont(new Font("Segoe UI", Font.PLAIN, 12)); detailAbout.setAlignmentX(Component.LEFT_ALIGNMENT);
        JSeparator divider = new JSeparator(); divider.setForeground(themeMode == ThemeMode.DARK ? new Color(0x27364D) : new Color(0xDDE5EC)); divider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        JLabel chatSection = new JLabel("CURRENT AUDIENCE"); chatSection.setForeground(MUTED); chatSection.setFont(new Font("Segoe UI", Font.BOLD, 10)); chatSection.setAlignmentX(Component.LEFT_ALIGNMENT);
        audienceDetails = new JLabel("To everyone"); audienceDetails.setForeground(FG); audienceDetails.setFont(new Font("Segoe UI", Font.PLAIN, 12)); audienceDetails.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel networkSection = new JLabel("CONNECTION"); networkSection.setForeground(MUTED); networkSection.setFont(new Font("Segoe UI", Font.BOLD, 10)); networkSection.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel mediaSection = new JLabel("SHARED MEDIA"); mediaSection.setForeground(MUTED); mediaSection.setFont(new Font("Segoe UI", Font.BOLD, 10)); mediaSection.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel noMedia = new JLabel(transferClient != null ? "Files: paperclip button, max 20 MB" : "Files need the integrated server"); noMedia.setForeground(MUTED); noMedia.setFont(new Font("Segoe UI", Font.PLAIN, 11)); noMedia.setAlignmentX(Component.LEFT_ALIGNMENT);
        connectionInfo = new JLabel("Connected · " + (tls ? "TLS" : "TCP") + " · " + serverAddress.getHostAddress() + ":" + port.getText().trim()); connectionInfo.setForeground(FG); connectionInfo.setFont(new Font("Segoe UI", Font.PLAIN, 12)); connectionInfo.setAlignmentX(Component.LEFT_ALIGNMENT); connectionInfo.setVerticalAlignment(SwingConstants.TOP);
        content.add(section); content.add(Box.createVerticalStrut(24)); content.add(avatar); content.add(Box.createVerticalStrut(14)); content.add(detailName); content.add(Box.createVerticalStrut(5)); content.add(detailStatus); content.add(Box.createVerticalStrut(8)); content.add(detailAbout); content.add(Box.createVerticalStrut(22)); content.add(divider); content.add(Box.createVerticalStrut(20)); content.add(chatSection); content.add(Box.createVerticalStrut(9)); content.add(audienceDetails); content.add(Box.createVerticalStrut(24)); content.add(mediaSection); content.add(Box.createVerticalStrut(9)); content.add(noMedia); content.add(Box.createVerticalStrut(24)); content.add(networkSection); content.add(Box.createVerticalStrut(9)); content.add(connectionInfo); content.add(Box.createVerticalGlue());
        panel.add(content, BorderLayout.CENTER); renderDetails(); return panel;
    }

    private void updateDetailsVisibility() {
        if (detailsPanel == null || appRoot == null || detailsToggle == null) return;
        boolean show = detailsExpanded && frame.getWidth() >= 1120;
        detailsPanel.setVisible(show); detailsToggle.setToolTipText(show ? "Hide details panel" : "Show details panel");
        appRoot.revalidate(); appRoot.repaint();
    }

    private void renderDetails() {
        if (detailName == null || audienceDetails == null || everyone == null) return;
        Set<String> ids = selectedRecipientIds();
        audienceDetails.setText(recipientHint == null ? "" : recipientHint.getText());
        if (everyone.isSelected()) { detailName.setText("Everyone"); detailStatus.setText(knownUsers.size() + " people online"); detailAbout.setText("Broadcast conversation"); }
        else if (ids.size() == 1) { String id = ids.iterator().next(); String name = knownUsers.getOrDefault(id, "Selected person"); detailName.setText(name); detailStatus.setText(awayUsers.contains(id) ? "●  Away (no heartbeat)" : "●  Online"); detailAbout.setText("Private LAN conversation"); }
        else if (!ids.isEmpty()) { detailName.setText("Group message"); detailStatus.setText(ids.size() + " recipients selected"); detailAbout.setText("Multi-recipient conversation"); }
        else { detailName.setText(currentUser); detailStatus.setText("●  Online"); detailAbout.setText("Choose people to start a conversation"); }
    }

    private static String initials(String name) {
        if (name == null || name.isBlank()) return "S";
        String[] words = name.trim().split("\\s+"); return words.length > 1 ? (words[0].substring(0, 1) + words[1].substring(0, 1)).toUpperCase(Locale.ROOT) : words[0].substring(0, 1).toUpperCase(Locale.ROOT);
    }

    private void sendChat() {
        String text = input.getText().trim(); if (text.isEmpty()) return;
        StringBuilder frame = new StringBuilder("CHAT\t").append(Protocol.enc(text));
        if (everyone.isSelected()) frame.append("\t*");
        else { Set<String> ids = selectedRecipientIds(); if (ids.isEmpty()) { addNotice("Choose one or more people in the sidebar first."); return; } for (String id : ids) frame.append('\t').append(id); }
        stopTyping(); sendAsync(frame.toString()); input.setText("");
    }

    private void sendAsync(String frame) {
        ExecutorService queue = writer; if (!connected || queue == null) return;
        queue.execute(() -> { try { synchronized (this) { out.write(Protocol.frame(frame)); out.flush(); } } catch (Exception ex) { SwingUtilities.invokeLater(() -> { if (connected) addNotice("Connection lost while sending."); }); } });
    }

    private void disconnect() {
        connected = false; localTyping = false;
        if (typingIdleTimer != null) typingIdleTimer.stop(); if (typingExpiryTimer != null) typingExpiryTimer.stop(); typingUsers.clear(); history.clear();
        receipts.clear(); readReceiptsSent.clear();
        if (transferClient != null) { transferClient.close(); transferClient = null; }
        if (transferWindow != null) { transferWindow.close(); transferWindow = null; }
        sessionToken = null;
        if (writer != null) writer.shutdownNow();
        pendingUdpPings.clear(); try { if (heartbeat != null) heartbeat.close(); if (socket != null) socket.close(); } catch (IOException ignored) { }
        heartbeat = null; socket = null; in = null; out = null;
    }

    private Color borderColor() { return themeMode == ThemeMode.DARK ? new Color(0x2A3338) : new Color(0xDDE5E8); }

    private void styleScrollBar(JScrollPane pane) {
        JScrollBar bar = pane.getVerticalScrollBar(); bar.setPreferredSize(new Dimension(7, Integer.MAX_VALUE)); bar.setBackground(SIDEBAR); bar.setForeground(ACCENT);
        bar.setUI(new javax.swing.plaf.basic.BasicScrollBarUI() {
            @Override protected void configureScrollBarColors() { thumbColor = new Color(ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue(), 135); trackColor = SIDEBAR; }
            @Override protected JButton createDecreaseButton(int orientation) { return zeroButton(); }
            @Override protected JButton createIncreaseButton(int orientation) { return zeroButton(); }
            private JButton zeroButton() { JButton b = new JButton(); b.setPreferredSize(new Dimension(0, 0)); b.setMinimumSize(new Dimension(0, 0)); b.setMaximumSize(new Dimension(0, 0)); return b; }
            @Override protected void paintThumb(Graphics g, JComponent c, Rectangle r) { if (!r.isEmpty()) { Graphics2D g2 = (Graphics2D) g.create(); g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g2.setColor(thumbColor); g2.fillRoundRect(r.x + 1, r.y + 2, Math.max(3, r.width - 2), Math.max(8, r.height - 4), 7, 7); g2.dispose(); } }
        });
    }

    private JButton iconButton(String icon, String tooltip) { GlyphButton button = new GlyphButton(icon); button.setToolTipText(tooltip); return button; }

    private void showEmojiPicker(Component anchor) {
        JPopupMenu menu = new JPopupMenu(); menu.setBackground(SURFACE_2);
        for (String emoji : new String[]{"🙂", "😂", "❤️", "👍", "🎉", "🙏"}) { JMenuItem item = new JMenuItem(emoji); item.setOpaque(true); item.setBackground(SURFACE_2); item.setForeground(FG); item.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 18)); item.addActionListener(e -> input.insert(emoji, input.getCaretPosition())); menu.add(item); }
        menu.show(anchor, 0, -menu.getPreferredSize().height);
    }

    private JLabel fieldLabel(String text) { JLabel label = new JLabel(text); label.setForeground(MUTED); label.setFont(new Font("SansSerif", Font.BOLD, 10)); label.setAlignmentX(Component.LEFT_ALIGNMENT); return label; }
    private JTextField field(String text) { JTextField field = new JTextField(text); styleField(field); return field; }
    private void styleField(JTextField field) { field.setBackground(SURFACE); field.setForeground(FG); field.setCaretColor(FG); field.setFont(new Font("SansSerif", Font.PLAIN, 13)); Color line = themeMode == ThemeMode.DARK ? new Color(54, 68, 88) : new Color(195, 207, 220); field.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(line), new EmptyBorder(11, 12, 11, 12))); field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44)); field.setAlignmentX(Component.LEFT_ALIGNMENT); }
    private JButton button(String text) { ModernButton button = new ModernButton(text, true); button.setFont(new Font("Segoe UI", Font.BOLD, 13)); button.setBorder(new EmptyBorder(10, 16, 10, 16)); return button; }
    private JButton smallButton(String text) { ModernButton button = new ModernButton(text, false); button.setFont(new Font("Segoe UI", Font.PLAIN, 11)); button.setBorder(new EmptyBorder(8, 12, 8, 12)); return button; }
    private record ConnectionResult(Socket socket, InetAddress address, DataInputStream input, String sessionId, String tlsVersion, String tlsCipher, String account, Role role, String token) { }
    private record TypingUser(String name, long lastUpdate, Set<String> audienceIds, boolean broadcast) { }
    private static final class RoundedPanel extends JPanel {
        private final Color fill; private final int radius; RoundedPanel(Color fill, int radius) { this.fill = fill; this.radius = radius; setOpaque(false); }
        @Override protected void paintComponent(Graphics graphics) { Graphics2D g = (Graphics2D) graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(fill); g.fillRoundRect(0, 0, getWidth(), getHeight(), radius, radius); g.dispose(); super.paintComponent(graphics); }
    }

    private final class ModernButton extends JButton {
        private final boolean primary;
        ModernButton(String text, boolean primary) { super(text); this.primary = primary; setOpaque(false); setContentAreaFilled(false); setBorderPainted(false); setFocusPainted(false); setForeground(primary ? (themeMode == ThemeMode.DARK ? new Color(0x072221) : Color.WHITE) : FG); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); setRolloverEnabled(true); }
        @Override protected void paintComponent(Graphics graphics) { Graphics2D g=(Graphics2D)graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); Color fill=primary?ACCENT:(getModel().isRollover()?SURFACE_2:SURFACE); if(!isEnabled()) fill=SIDEBAR; g.setColor(fill); g.fillRoundRect(0,0,getWidth(),getHeight(),14,14); g.dispose(); super.paintComponent(graphics); }
    }

    private final class GlyphButton extends JButton {
        private final String glyph; private boolean active;
        GlyphButton(String glyph) { this.glyph=glyph; setPreferredSize(new Dimension(38,38)); setMinimumSize(new Dimension(34,34)); setMaximumSize(new Dimension(42,42)); setOpaque(false); setContentAreaFilled(false); setBorderPainted(false); setFocusPainted(false); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); setRolloverEnabled(true); }
        void setActive(boolean active) { this.active=active; }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g=(Graphics2D)graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            if(active || getModel().isRollover()) { g.setColor(active?new Color(ACCENT.getRed(),ACCENT.getGreen(),ACCENT.getBlue(),themeMode==ThemeMode.DARK?38:28):SURFACE_2); g.fillRoundRect(1,1,getWidth()-2,getHeight()-2,12,12); }
            g.setColor(isEnabled()?(active?ACCENT:MUTED):new Color(MUTED.getRed(),MUTED.getGreen(),MUTED.getBlue(),110)); g.setStroke(new BasicStroke(1.8f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND)); int x=getWidth()/2,y=getHeight()/2;
            switch(glyph) {
                case "search" -> { g.drawOval(x-6,y-6,11,11); g.drawLine(x+3,y+3,x+8,y+8); }
                case "chats" -> { g.drawRoundRect(x-9,y-7,18,14,5,5); g.drawLine(x-3,y+7,x-6,y+11); }
                case "teams" -> { g.drawOval(x-3,y-8,7,7); g.drawArc(x-9,y-1,18,14,0,180); g.drawArc(x-13,y-1,9,12,10,155); g.drawArc(x+4,y-1,9,12,15,155); }
                case "contacts" -> { g.drawOval(x-4,y-9,8,8); g.drawArc(x-9,y-1,18,14,0,180); }
                case "settings" -> { g.drawOval(x-7,y-7,14,14); g.drawOval(x-2,y-2,4,4); for(int i=0;i<8;i++){double a=i*Math.PI/4; g.drawLine(x+(int)(Math.cos(a)*9),y+(int)(Math.sin(a)*9),x+(int)(Math.cos(a)*11),y+(int)(Math.sin(a)*11));} }
                case "compose" -> { g.drawRoundRect(x-8,y-8,14,16,3,3); g.drawLine(x-3,y+4,x+8,y-7); g.drawLine(x-4,y+7,x-1,y+6); }
                case "plus" -> { g.drawLine(x-6,y,x+6,y); g.drawLine(x,y-6,x,y+6); }
                case "attach" -> { g.drawArc(x-6,y-9,12,17,180,180); g.drawArc(x-3,y-6,7,12,180,180); g.drawLine(x-6,y,x-1,y+6); }
                case "emoji" -> { g.drawOval(x-8,y-8,16,16); g.fillOval(x-4,y-3,2,2); g.fillOval(x+2,y-3,2,2); g.drawArc(x-4,y-1,8,6,200,140); }
                case "mic" -> { g.drawRoundRect(x-4,y-9,8,13,7,7); g.drawArc(x-7,y-3,14,12,180,180); g.drawLine(x,y+8,x,y+11); g.drawLine(x-4,y+11,x+4,y+11); }
                case "details" -> { g.drawRoundRect(x-9,y-8,18,16,3,3); g.drawLine(x+2,y-7,x+2,y+7); }
                default -> { g.drawOval(x-7,y-7,14,14); }
            }
            g.dispose();
        }
    }

    private final class SendButton extends JButton {
        SendButton() { setPreferredSize(new Dimension(42,42)); setMinimumSize(new Dimension(42,42)); setMaximumSize(new Dimension(42,42)); setOpaque(false); setContentAreaFilled(false); setBorderPainted(false); setFocusPainted(false); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); setToolTipText("Send message"); }
        @Override protected void paintComponent(Graphics graphics) { Graphics2D g=(Graphics2D)graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(getModel().isRollover()?ACCENT.brighter():ACCENT); g.fillOval(1,1,getWidth()-2,getHeight()-2); g.setColor(themeMode==ThemeMode.DARK?new Color(0x072221):Color.WHITE); g.setStroke(new BasicStroke(2f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND)); int x=getWidth()/2,y=getHeight()/2; g.drawLine(x-7,y,x+6,y); g.drawLine(x+1,y-5,x+6,y); g.drawLine(x+1,y+5,x+6,y); g.dispose(); }
    }

    private final class ConversationRow extends JPanel {
        private final Color normal; private boolean selected, hovered;
        ConversationRow(String name,String preview,String initials,boolean selected,boolean online) {
            this.selected=selected; normal=SIDEBAR; setLayout(new BorderLayout(11,0)); setBorder(new EmptyBorder(10,11,10,10)); setOpaque(false); setPreferredSize(new Dimension(260,70)); setMaximumSize(new Dimension(Integer.MAX_VALUE,70));
            AvatarBadge avatar=new AvatarBadge(initials,online?ACCENT_DARK:SURFACE_2,online,42);
            JPanel words=new JPanel(); words.setOpaque(false); words.setLayout(new BoxLayout(words,BoxLayout.Y_AXIS)); JLabel title=new JLabel(name); title.setForeground(FG); title.setFont(new Font("Segoe UI",Font.BOLD,12)); title.setAlignmentX(Component.LEFT_ALIGNMENT); JLabel sub=new JLabel(preview); sub.setForeground(MUTED); sub.setFont(new Font("Segoe UI",Font.PLAIN,10)); sub.setAlignmentX(Component.LEFT_ALIGNMENT); words.add(Box.createVerticalGlue()); words.add(title); words.add(Box.createVerticalStrut(5)); words.add(sub); words.add(Box.createVerticalGlue()); add(avatar,BorderLayout.WEST); add(words,BorderLayout.CENTER); addMouseListener(new MouseAdapter(){@Override public void mouseEntered(MouseEvent e){hovered=true;repaint();}@Override public void mouseExited(MouseEvent e){hovered=false;repaint();}});
        }
        @Override protected void paintComponent(Graphics graphics) { Graphics2D g=(Graphics2D)graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(selected?new Color(ACCENT.getRed(),ACCENT.getGreen(),ACCENT.getBlue(),themeMode==ThemeMode.DARK?31:24):hovered?SURFACE_2:normal); g.fillRoundRect(3,2,getWidth()-6,getHeight()-4,14,14); g.dispose(); super.paintComponent(graphics); }
    }

    private final class AvatarBadge extends JComponent {
        private final String initials; private final Color fill; private final boolean online; private final int size;
        AvatarBadge(String initials,Color fill,boolean online,int size) { this.initials=initials; this.fill=fill; this.online=online; this.size=size; setPreferredSize(new Dimension(size,size)); setMinimumSize(new Dimension(size,size)); setMaximumSize(new Dimension(size,size)); setToolTipText(initials); }
        @Override protected void paintComponent(Graphics graphics) { Graphics2D g=(Graphics2D)graphics.create(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON); g.setColor(fill); g.fillOval(1,1,size-2,size-2); g.setColor(themeMode==ThemeMode.DARK?Color.WHITE:FG); g.setFont(new Font("Segoe UI",Font.BOLD,Math.max(10,size/3))); FontMetrics fm=g.getFontMetrics(); g.drawString(initials,(size-fm.stringWidth(initials))/2,(size-fm.getHeight())/2+fm.getAscent()); if(online){g.setColor(themeMode==ThemeMode.DARK?new Color(0x080D10):Color.WHITE);g.fillOval(size-13,size-13,13,13);g.setColor(new Color(0x39C784));g.fillOval(size-11,size-11,9,9);} g.dispose(); }
    }

    private static final class ScrollableColumn extends JPanel implements Scrollable {
        ScrollableColumn(Color background) { setBackground(background); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visibleRect,int orientation,int direction) { return 24; }
        @Override public int getScrollableBlockIncrement(Rectangle visibleRect,int orientation,int direction) { return Math.max(48,visibleRect.height-48); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return getParent() != null && getPreferredSize().height < getParent().getHeight(); }
    }
}
