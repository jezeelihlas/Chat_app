# Networking concepts in SYNQ

Each concept has a real job in the integrated application. Port numbers are the defaults; UDP and file ports are derived from the chat port (+1 and +2).

## TCP/IP and reliability (M1)
- **Framing.** TCP is an ordered, reliable byte stream with no message boundaries. `Protocol` adds a 4-byte big-endian length prefix and a UTF-8 body (at most 64 KiB), so the receiver can rebuild frames that TCP split or merged. Fields are TAB-separated, and user text is Base64URL.
- **Identifiers.** The server issues a UUID per session and per message and sets the timestamps. Routing (private, selected group, broadcast) uses session UUIDs, never display names.
- **Receipts.**
  - `DELIVERED` goes to the sender once every recipient's copy has been completely written to that recipient's socket. In NIO this is tracked across partial writes; in classic mode it follows the blocking writes.
  - `READ` is sent by a recipient's client when the message is on screen in its focused window. The server forwards it only from real recipients, and only once.
  - The UI shows • (sent), ✓ (delivered) and ✓✓ (read by every recipient).
  - DELIVERED means "handed to the recipient's TCP connection"; only READ confirms end to end.
- **Timeouts and errors.**
  - Connects use a 5 s timeout. The chat socket has `setSoTimeout(10 s)`: when nothing arrives the client sends `TCP_PING`, and a second silent period ends the connection.
  - `FrameReader` keeps partial frames across a `SocketTimeoutException`.
  - `ConnectionErrors` turns `ConnectException`, `SocketTimeoutException`, `UnknownHostException`, `NoRouteToHostException`, TLS and reset errors into clear messages.
  - TCP keepalive is on and Nagle is off (`TCP_NODELAY`).

## UDP and multicast (M2)
- **Heartbeat and ping (UDP 5001).**
  - Every 2 s the client sends `HEARTBEAT session seq` and `PING id session`. The server only accepts datagrams that name a live session and come from that session's TCP IP address.
  - `PONG` gives the client its RTT.
  - Sequence numbers let the server count missed (gaps), out-of-order (late) and duplicate datagrams. `HEARTBEAT_ACK` returns these counters and the client shows "UDP loss x%".
  - A session with no heartbeat for 10 s is shown as **away** in the roster. Chat over TCP keeps working, because presence and connection are separate.
  - `-Dsynq.demo.udploss=N` makes a client skip N% of its heartbeats.
- **Multicast (230.0.0.50:5003, TTL 1).**
  - The server's `MulticastSocket` sends `ANNOUNCE name ip authPort chatPort filePort` every 2 s on every active IPv4 interface. Virtual-machine adapters are skipped.
  - Clients join the group on all interfaces and list the servers they hear. One datagram reaches every member, and TTL 1 keeps it on the local network.
  - Admin announcements (`LAN_NOTICE`) use the same group; each is sent twice because UDP may drop one, and clients ignore the repeat.
  - Every multicast field is validated, because anyone on the LAN can send to the group. IPs must be literals and are never looked up through DNS.

## Multithreading and synchronization (M3)
- **File service (TCP 5002).**
  - An acceptor thread hands each connection to `Executors.newFixedThreadPool(4)` as a `Callable<TransferResult>`, through an `ExecutorCompletionService`. A results thread takes each finished `Future` and logs it. A 5th simultaneous transfer waits in the queue.
  - Uploads go to one selected user in 64 KiB chunks. The server computes SHA-256 while receiving and compares it with the sender's hash, and the recipient checks it again after downloading. The limit is 20 MB.
- **Shared state.** `TransferRegistry` (active and completed transfers, total bytes) is updated by up to four workers at once, so its methods are `synchronized`. `-Dsynq.demo.unsync=true` uses an unsynchronized read-modify-write, and lost updates show in the `[transfers]` summary.
- **Client threads.** Transfers run on the client's own `ExecutorService`. A Swing `Timer` polls `Future.isDone()` and calls `get()` only once the transfer has finished, so the event thread never blocks. The chat connection has a reader thread and a single-thread writer queue, and `SwingWorker` does connect and login off the EDT.
- **Classic `server tcp`.** One worker thread per client: the pool grows to 256 threads, with a `SynchronousQueue` handing each client straight to a thread. This is the comparison for M4.

## Java NIO (M4)
- **Selector.** `NioChatServer` runs every client on one thread: a `Selector` with non-blocking `ServerSocketChannel` and `SocketChannel`s. `OP_WRITE` is requested only while a peer has queued output.
- **Buffers.** Each peer keeps an input `ByteBuffer`; `FrameDecoder` returns every complete frame and keeps the partial tail (`flip` / `mark` / `reset` / `compact`). An output queue keeps buffers that were only partly written.
- **Cross-thread work.** The file service pushing `FILE_OFFER` and the multicast admin check go through `execute()`: the task joins a queue and `selector.wakeup()` interrupts `select()`. Only the selector thread touches keys and buffers.
- **Batching and monitoring.** Roster frames are batched every 500 ms, and the accept backlog is 512. `ServerMonitor` prints the JVM thread count and client count every 5 s.
- **LoadBot.** It drives N connections from one client-side selector. Measured with 200 bots: the integrated NIO server used 15 JVM threads (13 idle), against 210 for `server tcp`.

## TLS security (M5)
- **TLS service (5443).**
  - Built with `SSLServerSocket`, a PKCS12 `KeyStore` and `KeyManagerFactory`; TLS 1.3 and 1.2 only.
  - The client trusts only `client-truststore.p12` (`TrustManagerFactory`) and enables hostname verification, so the IP or name it typed must be in the certificate SAN.
  - `generate-dev-certificates.ps1 -LanIp <ip>` adds a LAN IP for two-laptop use.
- **Passwords.** Stored as a 16-byte `SecureRandom` salt plus SHA-256 (`MessageDigest`), compared with `MessageDigest.isEqual`. The password never reaches disk or the chat port.
- **Tokens.** A 256-bit `SecureRandom` Base64URL token that expires after 2 h and is bound to the IP that logged in. The NIO JOIN must present one, otherwise the server sends `ERROR` and closes the connection.
- **Replay protection.** Every LOGIN carries a random nonce and the client's timestamp. A reused nonce, or a timestamp more than 120 s from the server's clock, is refused and logged as `replay rejected`.
- **Roles.** `-Dsynq.admins=…` grants ADMIN. Only ADMIN tokens may send multicast announcements, and the server checks this.
- **What is not encrypted.** The default chat port 5000 is plaintext (readable in Wireshark), on purpose, to contrast with 5443. `server tls` is the full-TLS chat mode.

## Addressing
`InetAddress` resolves the typed host once, and the same address is used for login, chat, UDP and files. The servers bind to all interfaces (`0.0.0.0`) unless given a bind address. A LAN client uses the server laptop's LAN IP, which it can find through multicast discovery.

## Not implemented
- Automatic reconnect: after a drop, the client returns to the sign-in screen and the user logs in again.
- Rooms, server-side chat history and voice.
- Offline file delivery: the recipient must be online, and a file is kept 15 minutes for one download.
- TLS on the NIO chat port, which would need `SSLEngine`.
