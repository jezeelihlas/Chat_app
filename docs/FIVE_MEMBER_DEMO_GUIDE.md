# SYNQ five-member network programming demo

**Module:** IN23-S5-IN3111 — Network Programming  
**Group:** 38  
**Members:** 234099V, 234092T, 234145K, 234014J, 234041M

| Member | Index | Name | Concept | Package |
| --- | --- | --- | --- | --- |
| M1 | `<M1 INDEX>` | `<M1 NAME>` | TCP reliability | `com.lanlink.tcp` |
| M2 | `<M2 INDEX>` | `<M2 NAME>` | UDP and multicast | `com.lanlink.udp` |
| M3 | `<M3 INDEX>` | `<M3 NAME>` | Multithreading and synchronization | `com.lanlink.transfer` |
| M4 | `<M4 INDEX>` | `<M4 NAME>` | Java NIO | `com.lanlink.nio` |
| M5 | `<M5 INDEX>` | `<M5 NAME>` | TLS security | `com.lanlink.security` |

The group has not yet decided who takes which part. Fill in `<M1 NAME>`/`<M1 INDEX>` … `<M5 NAME>`/`<M5 INDEX>` once it has.

The presentation is 10 minutes, about 2 minutes per member. Each member names the concept, points to their package, and runs the numbered steps below. Only describe what is listed here (see "Honest feature boundary" at the end).

## 0. Preparation (before the presentation, about 10 minutes)

All commands are PowerShell, run from the project folder.

1. In the first terminal, allow the helper scripts for this terminal only, then create the development certificates. Choose a password and remember it:
   ```powershell
   Set-ExecutionPolicy -Scope Process Bypass
   .\scripts\generate-dev-certificates.ps1
   ```
   For two laptops, use `-LanIp <server IP>` (see "Two laptops" below). Add `-Force` to replace existing certificates.
2. Prepare every terminal you open, including this one. The helper sets `$mvn` and asks once for the certificate password:
   ```powershell
   Set-ExecutionPolicy -Scope Process Bypass
   . .\scripts\demo-env.ps1
   ```
3. Build and run the tests (47 tests):
   ```powershell
   & $mvn clean package
   ```
4. Create the M3 test files: five 12 MB files and one 25 MB file.
   ```powershell
   New-Item -ItemType Directory -Force demo-files | Out-Null
   1..5 | ForEach-Object { $b = New-Object byte[] (12MB); (New-Object Random($_)).NextBytes($b); [IO.File]::WriteAllBytes("$PWD\demo-files\photo$_.bin", $b) }
   [IO.File]::WriteAllBytes("$PWD\demo-files\too-big.bin", (New-Object byte[] (25MB)))
   ```
5. **Terminal 1, server.** Keep it visible for the whole demo:
   ```powershell
   & $mvn exec:java "-Dexec.args=server" "-Dsynq.admins=admin" "-Dsynq.demo.chunkDelayMs=10"
   ```
   The banner lists all five services. `chunkDelayMs=10` makes the server read uploads slowly, so the M3 pool limit is visible. It does not affect chat.
6. **Terminals 2, 3 and 4, clients.** Run `& $mvn exec:java` in each. If Windows Firewall asks, allow Java on private networks. In each window, type a username and a password of at least 6 characters, then press **Create account**: `admin`, `alice`, `bob`. Also create `carol` and `dave` once, then close those two windows (M2 uses them). Next time, use **Log in**.

> Accounts are stored in `synq-users.db` as salt + SHA-256 hash. They survive server restarts.

---

## M1 — TCP reliability (`<M1 NAME>`, `<M1 INDEX>`)

**Say:** TCP gives a reliable, ordered byte stream. On top of it SYNQ adds length-prefixed frames, server-issued message ids, delivery and read receipts, and timeouts with clear errors.

1. In **alice**, select **bob** in the sidebar and send `Hello Bob`. The mark next to the message changes from **•** to **✓**: the server sent `DELIVERED` after it finished writing bob's copy into bob's socket. Terminal 1 shows `DELIVERED id=… written=1`.
2. Click **bob's** window and open the conversation with alice. Alice's mark turns **✓✓** (blue), because bob's client sent `READ` once the message was on screen in a focused window. Hover over the mark: "Delivered to 1 · read by 1 of 1".
3. Kill the server: press **Ctrl+C** in terminal 1. Every client shows a **Connection lost** dialog, for example "The connection to 127.0.0.1:5000 was reset: the server stopped…".
4. Press **Log in** while the server is down: "Nothing is listening on 127.0.0.1:5443 … (Step: TLS login …)". This is a `ConnectException`.
5. Change the server address to `10.255.255.1` and press **Log in**. After 5 s: "Timed out connecting to 10.255.255.1:5443". This is a `SocketTimeoutException` from the connect timeout. Set the address back to `127.0.0.1`.
6. Restart the server (in terminal 1, press Up arrow then Enter) and log alice and bob in again.

**Point to:** `tcp/ReceiptTracker` (the server only forwards READ from real recipients, once each), `nio/Delivery` with `NioChatServer.write()` (✓ only after the last byte of every recipient copy is written), `tcp/FrameReader`, `tcp/ConnectionErrors`, and `ChatClient.readLoop`. The read loop uses `setSoTimeout(10 s)`: when the server is silent the client sends `TCP_PING`, and a second silent period ends the connection with "stopped answering". That case appears when the server laptop drops off Wi-Fi without closing the socket.

---

## M2 — UDP and multicast (`<M2 NAME>`, `<M2 INDEX>`)

**Say:** UDP carries small, independent datagrams with no delivery or ordering guarantee. SYNQ uses it where a lost packet does not matter: heartbeats, RTT pings, and a multicast group for discovery and announcements.

1. Open a new terminal (`. .\scripts\demo-env.ps1` first) and start a client that skips 20% of its heartbeats:
   ```powershell
   & $mvn exec:java "-Dsynq.demo.udploss=20"
   ```
   The **SERVERS ON THIS LAN (MULTICAST)** list fills in by itself: "SYNQ on <PC> - <IP> (chat 5000, login 5443)". The server sends `ANNOUNCE` to 230.0.0.50:5003 every 2 s. Click the entry: the address and ports are filled in. Log in as **carol**.
2. In **admin**, click **Announce** and type `Demo starts now`. Every client shows a yellow banner, because one multicast datagram reaches every member of the group. It is sent twice and clients drop the repeat. Terminal 1 shows `MULTICAST LAN_NOTICE`.
3. After about 20 s, carol's header shows **UDP loss ~20% (n/m missed)**. Terminal 1 prints lines such as `UDP LOSS user=carol seq=17: 1 heartbeat(s) missing [received=14 missed=3 …]`. Each heartbeat carries a sequence number 1, 2, 3…, and the server spots the gaps. UDP never resends, but chat still works because it uses TCP.
4. In another new terminal, start a client that sends no heartbeats at all, and log in as **dave**:
   ```powershell
   & $mvn exec:java "-Dsynq.demo.udploss=100"
   ```
   About 10 s later everyone sees dave as **Away** (grey avatar). Terminal 1 shows `PRESENCE dave is now AWAY (no UDP heartbeat for 10 s)`. Send dave a message: it still arrives over TCP. Presence (UDP) and the connection (TCP) are separate.

**Point to:** `udp/MulticastAnnouncer` (`MulticastSocket`, `setTimeToLive(1)`, one send per interface), `udp/DiscoveryListener` (`joinGroup`), `udp/Announcement` / `LanNotice` (strict parsing, because anyone on the LAN can send to the group), `udp/HeartbeatMonitor` (missed, out-of-order, away) and `udp/UdpHeartbeatServer`.

---

## M3 — Multithreading and synchronization (`<M3 NAME>`, `<M3 INDEX>`)

**Say:** the file service runs every transfer as a `Callable<TransferResult>` on a fixed pool of 4 threads. The client uses its own `ExecutorService` and `Future`s, so the UI never waits. A `synchronized` registry is shared by all workers.

1. In **alice**, select **bob** only. Click the **paperclip**, select `photo1.bin` to `photo5.bin` in `demo-files`, then **Open**. The **SYNQ transfers** window shows four rows "Sending" and one "Waiting for a free server worker". Terminal 1 shows `FILE connection … pool: 4/4 workers busy, 1 waiting in queue` and `FILE UPLOAD start … thread=synq-file-worker-2`.
2. When the first four finish, the fifth starts on a freed worker. Alice's rows end with "Done: SHA-256 verified by the server". **Bob's** transfer window downloads each file automatically and shows "Done: SHA-256 verified, saved to synq-downloads\bob\photo1.bin"; bob recomputes the hash himself. Terminal 1: `[transfers] active=0 completed=5 registry.totalBytes=62,914,560 expected=62,914,560 -> consistent (every chunk counted)`.
3. Send `too-big.bin`: "too-big.bin is 25.0 MB; the limit is 20 MB". The client refuses before connecting, and the server enforces the same limit in the header check.
4. Race condition. Press **Ctrl+C** in terminal 1, then start the server with the registry's synchronization switched off:
   ```powershell
   & $mvn exec:java "-Dexec.args=server" "-Dsynq.admins=admin" "-Dsynq.demo.chunkDelayMs=10" "-Dsynq.demo.unsync=true"
   ```
   Log alice and bob in again and send the five files again. Terminal 1: `[transfers] … registry.totalBytes=… expected=62,914,560 -> LOST UPDATES: … bytes missing (race condition, -Dsynq.demo.unsync=true)`. Two workers read the same old total and both write back "old + n", so one update is lost.

**Point to:**
- `transfer/FileTransferServer`: `Executors.newFixedThreadPool(4)`, `ExecutorCompletionService`, and `TransferTask implements Callable<TransferResult>`. Uploads use 64 KiB chunks with a `MessageDigest` running as bytes arrive.
- `transfer/TransferRegistry`: the synchronized and unsynchronized `addBytes`. The demo pause only widens the race window; `-Dsynq.demo.raceWindowMs=2` without `unsync` keeps the same pause and stays correct.
- `transfer/FileTransferClient` and `TransferWindow`: the window polls `future.isDone()` and only calls `get()` once the transfer has finished.

---

## M4 — Java NIO (`<M4 NAME>`, `<M4 INDEX>`)

**Say:** the default chat server is one thread with a `Selector` watching every non-blocking `SocketChannel`. It never blocks, and it never needs one thread per client.

1. Close the extra client windows; keep one. Terminal 1 prints `[monitor] mode=nio clients=1 jvmThreads=NN` every 5 s.
2. In a new terminal (`. .\scripts\demo-env.ps1` first):
   ```powershell
   & $mvn exec:java "-Dexec.args=loadbot 200"
   ```
   LoadBot logs in once over TLS, then opens 200 connections from one client-side selector. Each bot messages another bot every 4 s. Terminal 1: `clients=201`, with **jvmThreads unchanged**.
3. Press **Ctrl+C** in the LoadBot terminal and in terminal 1. Start the classic thread-per-client server for comparison:
   ```powershell
   & $mvn exec:java "-Dexec.args=server tcp"
   ```
   Run `loadbot 200` again. It prints "TLS login … failed; joining WITHOUT a token", because the comparison mode has no login. Terminal 1 now shows `mode=tcp clients=200 jvmThreads` about 200 higher: one blocked thread per client.
4. Explain: `OP_ACCEPT`, `OP_READ` and `OP_WRITE` readiness; `FrameDecoder` keeps half-received frames; the per-peer output queue keeps half-written buffers; other threads hand work to the selector with `execute()` and `wakeup()`; roster updates are batched every 500 ms.
5. Stop LoadBot and the server, then restart the integrated server for M5:
   ```powershell
   & $mvn exec:java "-Dexec.args=server" "-Dsynq.admins=admin"
   ```

**Point to:** `nio/NioChatServer`, `NioPeer`, `FrameDecoder`, `LoadBot`, `ServerMonitor`. Running through Maven adds Maven's own threads, so compare the **change**: about +0 for NIO against about +200 for TCP. Measured directly with `java`: NIO 9 threads with 200 bots, TCP 210.

---

## M5 — TLS security (`<M5 NAME>`, `<M5 INDEX>`)

**Say:** passwords only travel inside TLS on 5443 and are stored as salted hashes. The server issues a short-lived token instead, and replayed logins are refused.

Preparation: install Wireshark with Npcap. Capture on **Adapter for loopback traffic capture** (on two laptops, capture the Wi-Fi adapter) with display filter `tcp.port == 5443 || tcp.port == 5000`.

1. Start the capture, then log in as **alice**.
2. Port 5443: `Client Hello` / `Server Hello` (TLSv1.3), then only `Application Data`. *Follow → TCP Stream* shows unreadable bytes, so the password is never visible.
3. Port 5000 (chat): *Follow → TCP Stream* shows readable `JOIN`, `USERS` and `CHAT` frames. Message text is Base64URL, which is an encoding and not encryption. Decode one in PowerShell:
   ```powershell
   $s = 'SGVsbG8gQm9i'; [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($s.Replace('-','+').Replace('_','/').PadRight([Math]::Ceiling($s.Length/4)*4,'=')))
   ```
   The session token is also visible here. That is why it only works from the IP that logged in and expires after 2 h. `server tls` encrypts the chat as well.
4. Show the account file. It holds the username, a 16-byte salt and a SHA-256 hash, never the password:
   ```powershell
   Get-Content synq-users.db
   ```
5. Replay attack:
   ```powershell
   & $mvn exec:java "-Dexec.args=replay-demo"
   ```
   The first LOGIN is ACCEPTED. The identical frame sent again is "REJECTED: this login request was already used (replay)". A fresh nonce with a 3-minute-old timestamp is "REJECTED: request is older than 120 s". Terminal 1: `replay rejected … reason=REPLAYED_NONCE` and `reason=STALE_TIMESTAMP`.
6. Roles: in **bob**, click **Announce**. The dialog says "Only admins can send LAN announcements (your role: USER)". Terminal 1: `ANNOUNCE rejected user=bob role=USER`. The admin's announcement worked in M2 because its token carries `ADMIN`.

**Point to:** `security/AuthServer` (`SSLServerSocket`, TLS 1.2/1.3), `TlsContexts` (`KeyStore` → `KeyManagerFactory` / `TrustManagerFactory` → `SSLContext`, plus hostname verification), `PasswordHasher` (`SecureRandom` salt, `MessageDigest` SHA-256, `MessageDigest.isEqual`), `UserStore`, `TokenStore`, `ReplayGuard`, and the token check in `NioChatServer.join`.

---

## Two laptops (server + client)

1. Connect both laptops to the **same phone hotspot**. Campus or enterprise Wi-Fi often isolates clients and blocks multicast; if discovery shows nothing, type the IP by hand.
2. On the server laptop, run `ipconfig` and note the Wi-Fi IPv4 address, for example `172.20.10.4`.
3. Create a certificate that includes that IP, then copy **only** `client-truststore.p12` into the project folder on the client laptop. Never copy `server.p12`. Both laptops use the same password in `demo-env.ps1`.
   ```powershell
   .\scripts\generate-dev-certificates.ps1 -LanIp 172.20.10.4 -Force
   ```
4. Windows Firewall, in an **Administrator** PowerShell. Run this on the server laptop; the client laptop needs the UDP rule for discovery.
   ```powershell
   New-NetFirewallRule -DisplayName "SYNQ TCP" -Direction Inbound -Protocol TCP -LocalPort 5000,5002,5443 -Action Allow -Profile Private,Public
   New-NetFirewallRule -DisplayName "SYNQ UDP" -Direction Inbound -Protocol UDP -LocalPort 5001,5003 -Action Allow -Profile Private,Public
   ```
   After the demo: `Remove-NetFirewallRule -DisplayName "SYNQ TCP","SYNQ UDP"`.
5. Sync both clocks (Settings → Time & language → Date & time → **Sync now**). A login whose timestamp differs from the server's clock by more than 120 s is refused as a possible replay.
6. On the client laptop, pick the server in **Servers on this LAN**, or type `172.20.10.4`. Hostname verification checks that address against the certificate SAN; a missing IP gives "Secure (TLS) connection … failed: … does not match this address".

## Beyond the lecture slides

- **MulticastSocket**: group addresses, `joinGroup` per interface, TTL 1 to stay on the LAN, and sending the same datagram on each interface.
- **Salted password hashing**: a 16-byte `SecureRandom` salt per user, SHA-256, and a constant-time comparison.
- **Session tokens**: 256-bit `SecureRandom` bearer tokens with an expiry, bound to the login IP.
- **Nonce + timestamp replay protection**: a nonce is used only once, inside a 120 s window.
- `ExecutorCompletionService`, which gives Futures in completion order.
- A selector task queue with `wakeup()` for safe cross-thread work in NIO.
- A timeout-tolerant frame reader, so a read timeout never breaks the framing.

## Honest feature boundary

**Implemented:**
- TCP chat with framing, UUID sessions, private / group / broadcast messages, typing indicators, and DELIVERED/READ receipts.
- Read and connect timeouts with friendly errors.
- The NIO default server, LoadBot and the thread monitor.
- UDP heartbeat/ping with sequence-gap loss statistics and away status.
- Multicast discovery and admin announcements.
- The TLS login service with salted hashes, IP-bound expiring tokens, a replay guard and the admin role.
- The TCP file service (pool of 4, Callable/Future, SHA-256 on both ends, synchronized registry, 20 MB limit).
- The `server tcp` and `server tls` comparison modes.

**Not implemented:**
- Automatic reconnect: after a drop, the user logs in again.
- Rooms and server-side chat history.
- Voice.
- Offline file delivery: the recipient must be online, and an upload is kept for 15 minutes and downloaded once.
- TLS on the NIO chat port, which would need `SSLEngine`.

**Limits to state if asked:**
- Chat on 5000 is plaintext by design.
- Salted SHA-256 is fast; production systems use PBKDF2, bcrypt or Argon2.
- ✓ means "written to the recipient's socket"; ✓✓ is the end-to-end confirmation.
- The race demo uses a deliberately widened window.
- LoadBot bots send no heartbeats, so they correctly show as away.
- The two-laptop setup must be rehearsed on the actual devices.
