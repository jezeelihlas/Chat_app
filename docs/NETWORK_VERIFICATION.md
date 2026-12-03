# SYNQ network verification report

**Scope:** automated tests and loopback checks on one Windows 11 laptop (JDK 21, Maven 3.9), automated and loopback checks run on 28 November 2026, manual GUI tests on 3 December 2026. Nothing here claims a test across two laptops; see "Not yet verified".

## Automated tests

`mvn clean package` ran **47 tests: 47 passed, 0 failed, 0 errors, 0 skipped**.

| Area | Test class (tests) | What it proves |
| --- | --- | --- |
| Protocol | `ProtocolTest` (4) | Framing, Unicode, size limit, malformed UTF-8, partial and multiple frames |
| History | `ChatHistoryTest` (5) | Bounded, deduplicated, ordered client history and participant filtering |
| Transports | `ChatServerIntegrationTest` (7) | Classic and NIO routing and typing, five concurrent clients, UDP ping/heartbeat, TLS trust (trusted accepted; untrusted and plaintext rejected) |
| M1 TCP | `ReceiptIntegrationTest` (2: nio, classic) | DELIVERED with the recipient count, READ forwarded once and only from real recipients, broadcast count, `TCP_PING` / `TCP_PONG` |
| M1 TCP | `FrameReaderTest` (2) | Read timeouts inside and between frames keep the framing; EOF mid-frame is detected |
| M1 TCP | `ConnectionErrorsTest` (2) | A real refused connection and the other exception types give friendly messages |
| M2 UDP | `AnnouncementTest` (3) | ANNOUNCE and LAN_NOTICE round trip; malformed, hostname and out-of-range input rejected |
| M2 UDP | `HeartbeatMonitorTest` (3) | Gaps → missed, late → out-of-order, duplicates, separate sessions, away after 10 s |
| M2 UDP | `UdpMulticastIntegrationTest` (2) | `HEARTBEAT_ACK` counters over real UDP (seq 1, 2, 5, 3 → missed 2, then 1 + 1 late); multicast ANNOUNCE and LAN_NOTICE delivered through a real group, repeat dropped |
| M3 threads | `ChecksumAndRegistryTest` (3) | SHA-256 test vector; synchronized registry exact with 4 workers × 20 000 updates; safe file names |
| M3 threads | `FileTransferIntegrationTest` (1) | Upload → FILE_OFFER over NIO chat → download, byte-identical, SHA-256 on both sides; >20 MB refused by client and server; forged token and foreign session refused; corrupted upload rejected |
| M4 NIO | `FrameDecoderTest` (3) | Frames delivered 1 byte at a time, several per read, partial tail kept, bad length rejected |
| M4 NIO | `NioJoinTokenTest` (3) | JOIN with a valid token in 1-byte fragments accepted with the account name; no token, unknown, expired or foreign-IP token → ERROR + close |
| M5 TLS | `PasswordHasherTest` (2) | Salt per user, equal passwords hash differently, account file never contains the password |
| M5 TLS | `ReplayGuardTest` (4) | Nonce once only, 120 s window both ways, replay after the window fails on its timestamp, malformed nonces |
| M5 TLS | `AuthServerTest` (1) | Register and login over real TLS, token accepted, wrong password, duplicate user, replayed and stale LOGIN refused, admin role, untrusted client rejected |

## Live loopback checks (28 November 2026)

These were run on the built classes, not just the unit tests:

| Check | Result |
| --- | --- |
| LoadBot 200 → `server nio` (plain `java`, 3 s monitor) | `clients=200 jvmThreads=9`, 0 failures, about 50 chats/s |
| LoadBot 200 → `server tcp` | `clients=200 jvmThreads=210` (one thread per client) |
| Integrated `server` + LoadBot 50 with TLS login | LoadBot logged in once over TLS 1.3, 50 bots joined with the token; `jvmThreads=14` |
| `replay-demo` against the integrated server | First LOGIN accepted; identical frame → "already used (replay)"; 180 s old timestamp → "older than 120 s"; server logged `replay rejected … REPLAYED_NONCE` / `STALE_TIMESTAMP` |
| 5 × 15 MB uploads at once, `chunkDelayMs=10` | Server: `pool: 4/4 workers busy, 1 waiting in queue`. Four finished in about 3.8 s, the fifth (queued) in about 7.5 s; all SHA-256 verified; registry consistent |
| Same with `-Dsynq.demo.unsync=true` | `registry.totalBytes=31,457,280 expected=78,643,200 -> LOST UPDATES` |
| Control: synchronized with the same 2 ms race window | `78,643,200 = 78,643,200 -> consistent` (slower, because the lock serializes the pauses) |
| Swing client start-up next to the integrated server | No exceptions; multicast discovery listed the server on the Wi-Fi and loopback addresses |

Timings depend on the Windows timer, where `Thread.sleep(10)` takes about 15 ms.

## Manual GUI tests (3 December 2026)

The server and five clients (alice, bob, carol, dave and admin) ran on 127.0.0.1 in real windows on one Windows 11 laptop.

| Test | Result |
| --- | --- |
| Receipts: Alice sends to Bob, Bob opens the chat | Passed. •, then ✓ when the message reached Bob, then a blue ✓✓ when Bob opened the chat |
| Away status: client started with `-Dsynq.demo.udploss=100` | Passed. Dave was shown as away about 10 s after joining; a message to him was still delivered |
| UDP loss display: client started with `-Dsynq.demo.udploss=20` | Passed. Carol's header showed "UDP loss 16% (12/74 missed)" |
| LAN announcement from the admin user | Passed. The banner appeared on all five clients |
| Five files sent at once | Passed. Four rows "Sending", one "Waiting for a free server worker"; all five passed the SHA-256 check |
| Traffic on 5443 and 5000 recorded during a login and a message | Passed. The password was not visible on 5443; chat frames were readable on 5000 |
| Client idle for more than 10 s | Passed. The client sent `TCP_PING` and got `TCP_PONG`; the connection stayed open |

One defect was found and fixed: the chat list did not refresh after the second message.

## Not yet verified

- **Two laptops:** hotspot, firewall rules, LAN-IP certificate, multicast across devices.
- **Wireshark itself:** the 5443 and 5000 traffic was recorded with a relay that logged every byte, not with Wireshark.
- **A silent server:** the client closing the connection after a second silent 10 s period is covered by `FrameReaderTest` and the client code, but was not provoked live.

## Rerun

```powershell
. .\scripts\demo-env.ps1
& $mvn clean package
```

Surefire reports are written to `target/surefire-reports/`.
