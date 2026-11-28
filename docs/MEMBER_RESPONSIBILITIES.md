# Member responsibilities and viva guide

Each member owns one networking concept, one package, and one 2-minute demo (see [FIVE_MEMBER_DEMO_GUIDE.md](FIVE_MEMBER_DEMO_GUIDE.md)). Names and index numbers are placeholders until the group decides who takes which part.

| Member | Concept | Packages / classes | Java APIs used |
| --- | --- | --- | --- |
| M1 `<M1 INDEX>` `<M1 NAME>` | TCP reliability | `com.lanlink.tcp`: `ReceiptTracker`, `ReceiptBook`, `FrameReader`, `ConnectionErrors`. Delivery tracking in `nio.Delivery` / `NioChatServer.write()`, receipts in `ChatServer.routeClassic`. Client: `ChatClient.readLoop`, `connect`. `protocol.Protocol` / `Frames` | `Socket`, `ServerSocket`, `InetSocketAddress`, `Socket.connect(addr, timeout)`, `setSoTimeout`, `SocketTimeoutException`, `ConnectException`, `UnknownHostException`, `EOFException`, `DataInputStream` / `DataOutputStream` |
| M2 `<M2 INDEX>` `<M2 NAME>` | UDP and multicast | `com.lanlink.udp`: `UdpHeartbeatServer`, `HeartbeatMonitor`, `MulticastAnnouncer`, `DiscoveryListener`, `Announcement`, `LanNotice`. Client heartbeat in `ChatClient.startHeartbeat` | `DatagramSocket`, `DatagramPacket`, `MulticastSocket`, `joinGroup(SocketAddress, NetworkInterface)`, `setTimeToLive`, `setNetworkInterface`, `NetworkInterface`, `InetAddress` |
| M3 `<M3 INDEX>` `<M3 NAME>` | Multithreading and synchronization | `com.lanlink.transfer`: `FileTransferServer` (+ `TransferTask`), `FileTransferClient`, `TransferRegistry`, `TransferResult`, `Checksums`, `TransferWindow`. Also the classic per-client pool in `ChatServer` and the client reader/writer threads | `ExecutorService`, `Executors.newFixedThreadPool`, `Callable`, `Future`, `ExecutorCompletionService`, `ThreadPoolExecutor`, `synchronized`, `volatile`, `SwingWorker` / `javax.swing.Timer`, `MessageDigest` |
| M4 `<M4 INDEX>` `<M4 NAME>` | Java NIO | `com.lanlink.nio`: `NioChatServer`, `NioPeer`, `FrameDecoder`, `Delivery`, `LoadBot`, `ServerMonitor` | `Selector`, `SelectionKey` (`OP_ACCEPT` / `OP_CONNECT` / `OP_READ` / `OP_WRITE`), `ServerSocketChannel`, `SocketChannel`, `configureBlocking(false)`, `ByteBuffer` (`flip` / `compact` / `mark` / `reset`), `selector.wakeup()`, `ThreadMXBean` |
| M5 `<M5 INDEX>` `<M5 NAME>` | TLS security | `com.lanlink.security`: `AuthServer`, `AuthClient`, `TlsContexts`, `PasswordHasher`, `UserStore`, `TokenStore`, `ReplayGuard`, `Role`, `ReplayDemo`. Token check in `NioChatServer.join`. `scripts/generate-dev-certificates.ps1` | `SSLServerSocket`, `SSLSocket`, `SSLContext`, `KeyStore` (PKCS12), `KeyManagerFactory`, `TrustManagerFactory`, `SSLParameters.setEndpointIdentificationAlgorithm("HTTPS")`, `MessageDigest` (SHA-256), `SecureRandom`, `Base64` |

Shared integration, built by the whole group: `server.SynqServer` (starts every service), `server.Sessions`, `server.Log`, `protocol.Frames`, `client.ChatClient`.

## M1 — TCP reliability

- **What it does.** Every chat message gets a server UUID. The server sends `DELIVERED id count` once every recipient copy has been completely written to that recipient's socket. In NIO a copy can need several partial writes, and a `Delivery` counter tracks them. Recipients send `READ id` when the message is on screen in a focused window; the server forwards it only from real recipients, once each. The sender sees • → ✓ → ✓✓. The client connects with a 5 s timeout and reads with `setSoTimeout(10 s)`. After a silent period it sends `TCP_PING`, and a second silent period closes the connection with a clear message. `FrameReader` keeps partial frames so a timeout cannot corrupt framing.
- **Viva points.**
  - TCP is a byte stream, so the 4-byte length prefix restores message boundaries.
  - TCP keeps bytes in order, but the application still needs its own acknowledgements to know that a person saw a message.
  - ✓ means written to the recipient's socket (in the kernel send buffer), not yet confirmed by the peer; ✓✓ is the end-to-end confirmation.
  - `ConnectException` (nothing listening, RST) differs from `SocketTimeoutException` (no answer at all) and from `UnknownHostException` (name lookup failed).

## M2 — UDP and multicast

- **What it does.**
  - Every 2 s the client sends `HEARTBEAT session seq` and `PING id session` to UDP 5001. The server only accepts them from the IP that owns the TCP session.
  - `HeartbeatMonitor` counts missed (gaps), out-of-order (late) and duplicate datagrams. `HEARTBEAT_ACK` returns the counters, which the client shows as "UDP loss x%".
  - No heartbeat for 10 s marks the user away in the roster.
  - The server's `MulticastAnnouncer` sends `ANNOUNCE` to 230.0.0.50:5003 every 2 s on every active interface (TTL 1), and multicasts admin `LAN_NOTICE`s. Each notice is sent twice and clients drop the repeat.
  - `-Dsynq.demo.udploss=20` makes a client skip about 20% of heartbeats.
- **Viva points.**
  - UDP has no connection, retransmission or ordering, so sequence numbers are the only way the receiver can see loss or reordering.
  - Multicast sends one datagram to a group address, and the network delivers it to every member that joined.
  - TTL 1 keeps announcements on the local subnet.
  - Presence uses UDP while the connection uses TCP, which is why an "away" user can still receive chat.
  - Multicast is often blocked on enterprise or campus Wi-Fi.

## M3 — Multithreading and synchronization

- **What it does.**
  - The file service on 5002 has an acceptor thread that submits each connection as a `Callable<TransferResult>` to `Executors.newFixedThreadPool(4)` through an `ExecutorCompletionService`. A results thread takes the finished `Future`s.
  - A 5th simultaneous upload waits in the pool queue, and the client shows "Waiting for a free server worker".
  - Uploads arrive in 64 KiB chunks while a SHA-256 digest is computed; the server compares it with the sender's hash, and the receiver downloads and checks it again.
  - `TransferRegistry` holds active and completed transfers plus a total-bytes counter, and its methods are `synchronized`. `-Dsynq.demo.unsync=true` switches `addBytes` to an unsynchronized read-modify-write, so the final total is too small.
  - The client runs transfers on its own `ExecutorService`; a Swing `Timer` polls `future.isDone()` and only then calls `get()`.
  - 20 MB limit.
- **Viva points.**
  - A fixed pool bounds resource use, and extra tasks queue instead of creating more threads.
  - `Future.get()` blocks, so the UI checks `isDone()` first.
  - `totalBytes += n` is three steps (read, add, write); without a lock two threads can interleave and lose an update.
  - `synchronized` makes the steps atomic and visible to the other threads.
  - The demo's 2 ms pause only widens the window; the bug exists without it.

## M4 — Java NIO

- **What it does.**
  - The default chat server is one thread with a `Selector`. Non-blocking `SocketChannel`s report readiness: `OP_ACCEPT` for new clients, `OP_READ` when data has arrived, and `OP_WRITE` (requested only while a peer's output queue is not empty) when the socket can accept more bytes.
  - `FrameDecoder` reassembles frames that arrive in pieces or several at once.
  - Other threads (the file service sending `FILE_OFFER`) never touch the selector; they queue a task with `execute()`, which calls `wakeup()`.
  - Roster frames are batched every 500 ms.
  - `ServerMonitor` prints the JVM thread count and connected clients every 5 s.
  - `LoadBot` opens N connections from one client-side selector. Measured with 200 bots: NIO 9 JVM threads, classic `server tcp` 210 JVM threads.
- **Viva points.**
  - A blocking server needs one thread per connection.
  - A selector multiplexes many channels on one thread.
  - `read()` returns whatever is available, which can be half a frame.
  - `write()` can write only part of a buffer, so the rest is kept in a queue.
  - Only the selector thread changes keys and buffers.

## M5 — TLS security

- **What it does.**
  - The TLS auth service on 5443 (`SSLServerSocket`, TLS 1.2/1.3, PKCS12 key store) handles `REGISTER` and `LOGIN`.
  - Passwords are stored as a 16-byte `SecureRandom` salt plus SHA-256 in `synq-users.db`, compared in constant time.
  - LOGIN carries a random nonce and a timestamp. A reused nonce, or a timestamp more than 120 s away from the server clock, is rejected and logged as `replay rejected`.
  - A successful login returns a 256-bit `SecureRandom` token that expires after 2 h and is bound to the client IP. The NIO chat refuses a JOIN without a valid token.
  - `-Dsynq.admins=admin` gives the ADMIN role, which the chat server checks before multicasting an announcement.
  - The client verifies the certificate with its trust store and checks the hostname.
  - `generate-dev-certificates.ps1 -LanIp <ip>` adds the server's LAN IP to the SAN.
- **Viva points.**
  - TLS provides confidentiality and integrity, and server authentication through the certificate chain plus hostname check.
  - Salting defeats precomputed tables and makes equal passwords hash differently.
  - Plain SHA-256 is fast to brute-force; production would use PBKDF2, bcrypt or Argon2.
  - The token keeps the password off the plaintext chat port. It is visible there, which is why it is IP-bound and short-lived.
  - TLS already prevents network replay of its records; the nonce guard protects against replaying a captured LOGIN frame at the application level.

## Feature limits (state consistently)

- No automatic reconnect: after a drop the user logs in again.
- No rooms and no server-side history; client history is in memory, at most 500 messages.
- No voice.
- No offline file delivery: the recipient must be online, and a file is kept 15 minutes for one download.
- The chat port is not encrypted in the default mode (`server tls` encrypts chat but has no login, files or multicast).
- The two-laptop setup must be rehearsed on the real devices.
