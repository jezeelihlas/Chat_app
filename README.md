# SYNQ

SYNQ is a Java 17+ Swing LAN messenger built for the IN23-S5-IN3111 Network Programming module (Group 38). It is one integrated application in which every networking concept has a real job:

| Service | Port | Concept (member) | Package |
| --- | --- | --- | --- |
| NIO chat server (default) | TCP 5000 | Java NIO (M4); receipts and timeouts (M1) | `com.lanlink.nio`, `com.lanlink.tcp` |
| UDP heartbeat / ping | UDP 5001 | UDP: presence, RTT, loss statistics (M2) | `com.lanlink.udp` |
| TCP file service | TCP 5002 | Multithreading: pool of 4, Callable/Future, synchronized registry (M3) | `com.lanlink.transfer` |
| Multicast group | UDP 230.0.0.50:5003 | Multicast: discovery and LAN announcements (M2) | `com.lanlink.udp` |
| TLS auth service | TCP 5443 | TLS: login, salted hashes, tokens, replay guard (M5) | `com.lanlink.security` |

**Client flow:**
1. The client discovers the server by multicast.
2. It logs in over TLS and receives a session token.
3. It joins the NIO chat with that token.
4. It chats, with ✓ / ✓✓ receipts.
5. It sends files over 5002.
6. UDP heartbeats and pings run throughout.

The JDK networking APIs (`java.net`, `java.nio`, `javax.net.ssl`, `java.security`, `java.util.concurrent`) do all the networking, with no external libraries. The server keeps no chat database; accounts are salted hashes in a local file.

## Requirements

JDK 17 or 21 and Apache Maven. Check with `java -version` and `mvn -version`. In PowerShell you can dot-source `scripts/demo-env.ps1` to find Maven and set the TLS password for the current terminal:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
. .\scripts\demo-env.ps1        # sets $mvn and asks once for the certificate password
```

## Build and test

```powershell
& $mvn clean package             # 47 tests
```

See [NETWORK_VERIFICATION.md](docs/NETWORK_VERIFICATION.md) for what the tests and the live loopback checks cover.

## Run

1. Create the development certificates once. Keep `server.p12` private; `client-truststore.p12` goes to every client.
   ```powershell
   .\scripts\generate-dev-certificates.ps1                  # localhost only
   .\scripts\generate-dev-certificates.ps1 -LanIp 172.20.10.4 -Force   # also the server's LAN IP
   ```
2. Start the integrated server and leave it open. It needs `SYNQ_TLS_STOREPASS`, which `demo-env.ps1` sets.
   ```powershell
   & $mvn exec:java "-Dexec.args=server" "-Dsynq.admins=admin"
   ```
3. Start a client in another terminal. It needs `SYNQ_TLS_TRUSTPASS` and `client-truststore.p12` in the working folder.
   ```powershell
   & $mvn exec:java
   ```
   Pick the server under **Servers on this LAN**, or type its address. Enter a username and a password of at least 6 characters, then press **Create account** the first time and **Log in** afterwards.

To stop the server, press Ctrl+C. Accounts are kept in `synq-users.db`; received files go to `synq-downloads/<user>/`.

## Server modes

| Command | What runs |
| --- | --- |
| `server` or `server nio` | Integrated: TLS login, NIO chat, UDP, multicast, files |
| `server tcp` | Comparison: classic thread-per-client chat + UDP, no login (use `client --mode=tcp`) |
| `server tls` | Comparison: full-TLS chat + UDP, no login (use `client --mode=tls`) |
| `loadbot 200` | 200 bot connections from one selector thread (M4 demo) |
| `replay-demo` | Sends a captured LOGIN twice and an old one (M5 demo) |

Only one server can use a port at a time. Optional arguments are `server [mode] [port] [bindAddress]`.

## Settings and demo flags (`-D…` on the Maven command line)

| Property | Side | Default | Meaning |
| --- | --- | --- | --- |
| `synq.admins` | server | none | Comma-separated usernames with the ADMIN role (may send LAN announcements) |
| `synq.auth.port` | both | 5443 | TLS login port |
| `synq.users` | server | `synq-users.db` | Account file (salt + SHA-256 per user) |
| `synq.multicast` | both | `230.0.0.50:5003` | Multicast group |
| `lanlink.keystore` / `lanlink.truststore` | server / client | `server.p12` / `client-truststore.p12` | PKCS12 stores (passwords from `SYNQ_TLS_STOREPASS` / `SYNQ_TLS_TRUSTPASS`) |
| `synq.demo.udploss` | client | 0 | Skip this % of UDP heartbeats (M2 loss demo; 100 = go away) |
| `synq.demo.chunkDelayMs` | server | 0 | Slow the file reader per 64 KiB chunk so the 4-worker limit is visible (M3) |
| `synq.demo.unsync` | server | false | Unsynchronized registry counter: race-condition demo (M3) |
| `synq.demo.raceWindowMs` | server | 2 with unsync | Pause between read and write of the counter (widens the race window) |
| `synq.monitor.seconds` | server | 5 | Interval of the `[monitor]` thread/client line (M4) |
| `synq.readTimeoutMs` | client | 10000 | Chat read timeout before the `TCP_PING` probe (M1) |

## Connect across a LAN

Put both laptops on the same phone hotspot. Allow TCP 5000, 5002 and 5443, and UDP 5001 and 5003, through Windows Firewall. Create the certificate with the server's LAN IP and sync both clocks. The exact commands are in the "Two laptops" section of [FIVE_MEMBER_DEMO_GUIDE.md](docs/FIVE_MEMBER_DEMO_GUIDE.md). Campus Wi-Fi often blocks multicast; typing the server IP always works.

## Features

- Private, multi-recipient and broadcast chat, routed by server-issued session UUIDs. Typing indicators. Bounded in-memory client history (500 messages, cleared on disconnect). Dark and light themes.
- Message receipts: • sent, ✓ delivered (written to every recipient's socket), ✓✓ read by every recipient.
- Clear connection errors (refused, timed out, unknown host, TLS failure, reset). A 10 s read timeout with a `TCP_PING` probe.
- UDP RTT, the server's loss counters (missed / late) shown in the client, and away status after 10 s without heartbeats.
- Multicast server discovery and admin-only LAN announcements.
- TLS login with registration, salted SHA-256 hashes, 2 h IP-bound tokens, and nonce + timestamp replay protection (120 s window).
- File and image transfer to one user: up to 20 MB, 4 server workers, SHA-256 verified by the server and the receiver, with a progress window.

## Not implemented

- Automatic reconnect: after a drop, the user logs in again.
- Rooms and server-side history.
- Voice.
- Offline file delivery.
- TLS on the NIO chat port: the default chat port is plaintext; `server tls` is the encrypted-chat comparison mode.

## Documentation

- [ARCHITECTURE.md](docs/ARCHITECTURE.md): diagram, ports, threads, frames
- [NETWORK_CONCEPTS.md](docs/NETWORK_CONCEPTS.md): each concept and how SYNQ uses it
- [MEMBER_RESPONSIBILITIES.md](docs/MEMBER_RESPONSIBILITIES.md): member, concept, classes, Java APIs, viva points
- [FIVE_MEMBER_DEMO_GUIDE.md](docs/FIVE_MEMBER_DEMO_GUIDE.md): 2-minute demo per member, two-laptop setup, beyond the slides
- [DEMO_GUIDE.md](docs/DEMO_GUIDE.md): full rehearsal checklist
- [NETWORK_VERIFICATION.md](docs/NETWORK_VERIFICATION.md): test and live-check results
- All frame types: `src/main/java/com/lanlink/protocol/Frames.java`
