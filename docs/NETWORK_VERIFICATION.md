# SYNQ network verification report

**Scope:** automated tests and loopback checks on one Windows 11 laptop (JDK 21, Maven 3.9), run on 28 November 2026 on branch `upgrade/np-assignment`. Nothing here claims a test across two laptops; see "Not yet verified".

## Automated tests

`mvn clean package` ran **47 tests: 47 passed, 0 failed, 0 errors, 0 skipped**. The 16 original tests still pass. Only the three NIO integration tests changed, so that they join with a session token (required by the NIO server now).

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

## Live loopback checks (same day)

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

## Not yet verified

- **Interactive GUI flows.** Clicking Log in or Create account, seeing ✓ → ✓✓, the announcement banner, and the transfer window were built and compiled, and the protocol under each is covered by the tests above. They were **not** clicked through by a person. Rehearse them with [DEMO_GUIDE.md](DEMO_GUIDE.md).
- **Two laptops:** hotspot, firewall rules, LAN-IP certificate, multicast across devices.
- **Wireshark capture** of 5443 against 5000.
- **The read-timeout path** (server silently unreachable for 20 s) is covered by `FrameReaderTest` and the client code, but was not provoked live.

## Rerun

```powershell
. .\scripts\demo-env.ps1
& $mvn clean package
```

Surefire reports are written to `target/surefire-reports/`.
