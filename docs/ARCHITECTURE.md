# Architecture

SYNQ is one integrated LAN application. `server` (same as `server nio`) starts every service in one process (`SynqServer`). Each networking concept from the module has a real job, and each member's code lives in its own package.

## Services and ports

| Service | Port | Package (owner) | Job |
| --- | --- | --- | --- |
| NIO chat server (default) | TCP 5000 | `com.lanlink.nio` (M4) | Chat, typing, roster, receipts. JOIN must carry a session token. |
| UDP heartbeat / ping | UDP 5001 (chat + 1) | `com.lanlink.udp` (M2) | Presence (away after 10 s), RTT, sequence-number loss statistics |
| TCP file service | TCP 5002 (chat + 2) | `com.lanlink.transfer` (M3) | File/image upload to one user, pool of 4 workers, SHA-256 |
| Multicast group | UDP 230.0.0.50:5003, TTL 1 | `com.lanlink.udp` (M2) | Server discovery (`ANNOUNCE` every 2 s) and admin LAN announcements |
| TLS auth service | TCP 5443 | `com.lanlink.security` (M5) | REGISTER / LOGIN, issues session tokens |

Receipts and timeouts (M1, `com.lanlink.tcp`) run inside the chat connection on 5000.

Comparison modes keep the original designs: `server tcp` (classic thread per client) and `server tls` (full-TLS chat). Both run chat plus UDP only, with no login, files or multicast.

## Diagram

```
  CLIENT (Swing ChatClient)                                SERVER (`server` = SynqServer, one JVM)
  =========================                                ==============================================

                                multicast 230.0.0.50:5003 (UDP, TTL 1)
  DiscoveryListener   <------- ANNOUNCE name ip ports ----- MulticastAnnouncer                     [M2]
  "Servers on this LAN"        every 2 s, all interfaces      ^
  announcement banner <------- LAN_NOTICE (sent twice) -------+ ANNOUNCE_REQUEST, ADMIN role only

                                TCP 5443 + TLS 1.3/1.2
  AuthClient   ----- REGISTER / LOGIN user pass nonce ts --> AuthServer (SSLServerSocket, 4 threads) [M5]
               <---- LOGIN_OK token expiresAt role --------   UserStore: salt + SHA-256 only
                                                              ReplayGuard: nonce once, ts within 120 s
                                                              TokenStore: 2 h, bound to client IP
                                TCP 5000 (plaintext)                 | validate
  reader thread  <-- JOIN name token, CHAT, TYPING, READ --> NioChatServer  <-----+                [M4]
  writer queue       IDENTITY, USERS (online|away),          ONE selector thread; per-peer input
  setSoTimeout 10 s  DELIVERED, READ, FILE_OFFER             buffer + output queue; execute() queue
  TCP_PING probe                                             ReceiptTracker + Delivery (✓ / ✓✓)  [M1]

                                UDP 5001
  heartbeat thread ---- HEARTBEAT session seq, PING -----> UdpHeartbeatServer -> HeartbeatMonitor [M2]
  receiver thread  <--- HEARTBEAT_ACK seq recv missed late, PONG    (gaps, late, away after 10 s)

                                TCP 5002
  FileTransferClient -- UPLOAD header + 64 KiB chunks ----> FileTransferServer                    [M3]
  own ExecutorService <- UPLOAD_READY / UPLOAD_OK ---------   fixed pool of 4, Callable<TransferResult>
  Futures polled by   -- DOWNLOAD token id --------------->   ExecutorCompletionService
  TransferWindow      <- FILE header + bytes (re-verified) -   TransferRegistry (synchronized)
```

### Client flow

1. **Discover:** the client joins the multicast group and lists every `ANNOUNCE` it hears. Clicking a server fills in its IP and ports. Typing an IP by hand still works.
2. **Log in (TLS 5443):** the client verifies the server certificate against `client-truststore.p12` and checks that the hostname or IP is in the SAN. It then sends `LOGIN user pass nonce timestamp` and receives a token.
3. **Join (TCP 5000):** `JOIN name token`. The NIO server checks that the token exists, has not expired and came from the same IP. It replies `IDENTITY` and `USERS`.
4. **Chat:** messages carry server-issued UUIDs. The sender gets `DELIVERED` (✓) once every recipient copy is fully written to that recipient's socket. Each recipient sends `READ` when the message is on screen in its focused window, and the sender shows ✓✓ once all recipients have read it.
5. **Files (TCP 5002):** upload to one selected user. The recipient gets `FILE_OFFER` over chat, then downloads and re-checks the SHA-256.
6. **UDP 5001 throughout:** a heartbeat and a ping every 2 s. The server counts gaps in the sequence numbers. A user with no heartbeat for 10 s is shown as away.

## Threads (who runs what)

| Component | Threads |
| --- | --- |
| NIO chat | 1 selector thread for all clients. Other threads never touch keys or buffers; they queue work with `NioChatServer.execute()` and `selector.wakeup()`. |
| Classic `server tcp` | 1 acceptor, plus a pool that grows to one worker per client (max 256). This shows up in the monitor line. |
| TLS auth | 1 acceptor, plus a fixed pool of 4 (one short request per connection) |
| File service | 1 acceptor, a fixed pool of 4 workers, and 1 results thread (`ExecutorCompletionService.take()`) |
| UDP | 1 receive loop |
| Multicast | 1 scheduled thread (announce every 2 s, send notices) |
| Monitor | 1 scheduled thread: prints `[monitor] mode=… clients=… jvmThreads=…` every 5 s |
| Client | Swing EDT (UI only), a SwingWorker for connect/login, a reader thread, a single writer executor, UDP heartbeat and receiver threads, a multicast listener thread, and a pool of 6 for file transfers |

## Protocol

Every frame type is listed in one place, `src/main/java/com/lanlink/protocol/Frames.java`. The rules are the original ones:
- TCP frames have a 4-byte big-endian length prefix and a UTF-8 body of at most 64 KiB.
- Fields are TAB-separated.
- User text (names, messages, file names) is Base64URL.
- UDP and multicast send one frame per datagram.
- File bytes follow their text header raw on the 5002 connection.

| Connection | New or changed frames |
| --- | --- |
| Chat 5000 | `JOIN name token` (M5) · `USERS (id name online\|away)*` (M2) · `DELIVERED msgId count`, `READ msgId [readerId]`, `TCP_PING n` / `TCP_PONG n` (M1) · `ANNOUNCE_REQUEST text` (M2/M5) · `FILE_OFFER id senderId senderName fileName size sha256` (M3) |
| Auth 5443 (TLS) | `REGISTER user pass` → `REGISTERED user` · `LOGIN user pass nonce timestamp` → `LOGIN_OK token expiresAt role user` · `AUTH_ERROR reason` |
| UDP 5001 | `HEARTBEAT session seq` → `HEARTBEAT_ACK seq received missed outOfOrder` (a non-numeric id still gets the old 2-field reply) |
| Multicast 5003 | `ANNOUNCE name ip authPort chatPort filePort` · `LAN_NOTICE id from text timestamp` |
| Files 5002 | `UPLOAD token sender recipient name size sha256` → `UPLOAD_READY id`, then bytes, then `UPLOAD_OK id sha256`. `UPLOAD_FAILED reason`. `DOWNLOAD token id` → `FILE id name size sha256`, then bytes. `DOWNLOAD_FAILED reason`. |

## Shared server state

- `Sessions`: live sessions (id, display name, username, IP, and a thread-safe way to push a frame to the session). The UDP check uses it (session id and source IP must match), and so does the file service (to send `FILE_OFFER`).
- `TokenStore.shared()`: tokens issued by the auth service and checked by chat and files.
- `HeartbeatMonitor.shared()`: per-session heartbeat counters and presence.

The roster (`USERS`) is sent at most every 500 ms, so 200 joins in a burst produce a few roster frames instead of 200 × 200.

## Client history

Unchanged. Each client keeps a synchronized `ChatHistory` of at most 500 delivered messages in memory, filtered by the exact participant set, ordered by server timestamp, and cleared on disconnect. The server stores no chat history.
