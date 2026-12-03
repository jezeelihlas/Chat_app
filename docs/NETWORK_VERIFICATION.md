# SYNQ network verification report

**Scope:** one Windows 11 laptop (JDK 25, Maven 3.9.16). The automated tests and loopback checks ran on 1 December 2026, and the manual GUI tests on 3 December 2026. After the chat-list fix, the 47 automated tests were run again and passed. Nothing here claims a test across two laptops; see "Not yet verified".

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

## Live loopback checks (1 December 2026)

These were run on the built program, not just the unit tests. Each LoadBot run used 200 bots, one chat every 4 s per bot, for about 20 s.

| Check | Result |
| --- | --- |
| LoadBot 200 → integrated `server` (TLS login, then NIO chat) | `jvmThreads` 13 idle, 15 with 200 clients (+2); 0 failed clients |
| LoadBot 200 → `server tcp` | `jvmThreads` 10 idle, 210 with 200 clients (+200, one thread per client); 0 failed clients |
| `replay-demo` against the integrated server | TLS 1.3 with `TLS_AES_256_GCM_SHA384`. First LOGIN accepted (token bound to 127.0.0.1, valid 120 min); identical frame → "already used (replay)"; 180 s old timestamp → "older than 120 s"; server logged `REPLAYED_NONCE` / `STALE_TIMESTAMP` |
| 5 × 15 MB uploads at once, `chunkDelayMs=10` | Server: `4/4 workers busy, 1 waiting in queue`. Uploads 1 to 4 finished after about 2.75 s, the fifth (queued) after about 6.5 s; all SHA-256 verified |
| Same with `-Dsynq.demo.unsync=true` and a 2 ms race window | 41,746,432 bytes counted, 78,643,200 expected: `LOST UPDATES` (36,896,768 bytes, 47%) |
| Control: synchronized with the same 2 ms race window | 78,643,200 = 78,643,200, consistent. The first four uploads took 6.4 s instead of 4.4 s, because the lock serializes the pauses |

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
