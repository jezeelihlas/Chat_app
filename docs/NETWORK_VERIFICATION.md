# SYNQ network verification report

**Scope:** code and automated loopback integration checks in this repository. These results do not claim a test across separate laptops or a production deployment.

## Automated evidence

The latest full Maven run (28 November 2026) executed **16 tests: 15 passed and 1 failed; 0 errors, 0 skipped**. Five history tests and four protocol tests passed. Six of seven server integration tests passed, including classic TCP, NIO five-client concurrency and UDP cases, and TLS trust behavior. The failing case is `nioRoutesTypingAndPrivateGroupAndBroadcastMessages`: its initial loopback connection was refused even though the NIO server logged that it was listening. The failure also reproduces when run by itself; it needs further investigation. TLS negotiated TLS 1.3 in the local integration run. Tests use loopback sockets and a temporary certificate.

| Area | Status | Evidence and limits |
|---|---|---|
| TCP framing and routing | PASS | Protocol tests cover partial stream chunks, multiple frames, Unicode and size validation. Classic integration tests cover selective/group/broadcast routing and invalid recipients. |
| Multithreading | PASS | Five concurrent clients receive concurrent broadcasts without message corruption in classic and NIO integration checks. Classic/TLS worker threads and both server modes have a 256-client cap; the classic worker queue is bounded. |
| Java NIO | PARTIAL | NIO five-client concurrency, UDP, fragmented reads, and message routing pass other integration scenarios. The dedicated NIO typing/selective-routing test currently fails at initial loopback connect. Partial output buffers are queued in code, but a forced partial-write condition is not deterministic in this suite. |
| UDP heartbeat / RTT | PASS for request/reply; PARTIAL for presence | Heartbeat acknowledgement and ping/pong RTT are tested. The server now checks that UDP probes use a live TCP session ID and originate from that TCP session's IP. Simulated UDP loss leaves TCP chat operational. Heartbeat expiry does not update the online roster; TCP remains the source of online status. |
| TLS | PASS for local behavior | Trusted TLS clients connect; untrusted TLS and plaintext clients are rejected. This was tested on loopback with an ephemeral test certificate. |
| LAN across physical devices | NOT TESTED | Requires two devices on the same network and a firewall allowance for TCP port 5000 and UDP port 5001. |
| Rooms, persistence, read receipts, media, reconnect | MISSING | No server/client protocol or implementation exists for these features. |

## Rerun commands (PowerShell)

From the project directory, using the installed Maven executable:

```powershell
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" clean test
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" package
```

The full suite was run offline using a workspace copy of the existing Maven cache because the default Maven repository resolved to `C:\.m2\repository`, which was not writable, and network access was denied. The build compiled the updated sources. The complete suite still has the NIO case noted above. Cross-device LAN behavior has not been exercised in this run.

## Manual LAN verification

1. Build and test on the server laptop. Start one server mode and keep its terminal open.
2. Run at least two clients on other devices using the server laptop's LAN IPv4 address.
3. Check selective and broadcast messages, then check the server log for TCP connections and UDP heartbeat/ping activity.
4. Temporarily block UDP 5001 to verify TCP chat continues. Restore the firewall rule afterward.
5. For TLS, issue a certificate containing the server's LAN address in its SAN, install the issuer/certificate into the client truststore, and verify a trusted connection. Confirm an untrusted client is refused.

Do not call manual LAN behavior verified until that test is performed on real devices.
