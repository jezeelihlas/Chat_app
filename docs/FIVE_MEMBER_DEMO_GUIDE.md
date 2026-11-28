# SYNQ five-member network programming demo

**Module:** In23-S5-IN3111 — Network Programming  
**Group:** 38  
**Members:** 234099V, 234092T, 234145K, 234014J, 234041M

The work below divides the explanation and live demonstration across five members. Each member should introduce the concept, point to its implementation, then show the relevant behavior. Only describe the implemented behavior listed here.

## Shared setup

Use JDK 17 or 21 and Apache Maven. In PowerShell, change to the project folder, then run:

```powershell
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" clean test
```

Start the server in terminal 1:

```powershell
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" exec:java "-Dexec.args=server tcp 5000"
```

Start a client in a new terminal for each participant (repeat the command five times):

```powershell
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" exec:java
```

Connect each client to `127.0.0.1`, port `5000`, using distinct names. Stop the server with Ctrl+C before changing modes. The TCP server uses UDP port `5001` for heartbeat and ping datagrams.

## Member 1 — TCP and selective messaging

Explain ordered/reliable TCP delivery and the four-byte length-prefixed protocol. Show one-to-one and multi-recipient messages, then broadcast. Point to `Protocol.java`, `ChatServer.routeClassic`, and the client recipient-selection controls. Explain that server acceptance is not a delivered/read receipt.

## Member 2 — UDP heartbeat and RTT

Explain why a small UDP datagram suits lightweight liveness checks and why it is separate from chat. Show server logs for `HEARTBEAT` and `PING`, and the client network status latency. Briefly block or stop the UDP listener only if prepared to restore it; TCP chat should remain usable when UDP replies time out. Be clear that heartbeat timeout is not yet used to update roster presence.

## Member 3 — Multithreading

Explain the bounded classic server worker pool and the client's network reader/writer separation from Swing UI work. Have five clients connect and send broadcasts close together. Confirm each client receives the messages. Point to the connection thread names and the integration test for concurrent clients.

## Member 4 — Java NIO

Stop the TCP server and start NIO mode in terminal 1:

```powershell
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" exec:java "-Dexec.args=server nio 5000"
```

Connect clients again and repeat private/group messaging. Explain the selector, non-blocking channels, frame accumulation for partial reads, and queued output buffers. The app handles queued partial writes; the demo does not force an operating-system partial write.

## Member 5 — TLS and verification

Explain encryption and truststore/hostname validation. The local integration tests generate a temporary certificate and verify that trusted clients connect while an untrusted certificate and plaintext connection are rejected. For a live TLS demo, generate development certificates with `scripts/generate-dev-certificates.ps1`, then run:

```powershell
$env:SYNQ_TLS_STOREPASS = Read-Host 'Enter the certificate store password' -AsSecureString | ForEach-Object { [System.Net.NetworkCredential]::new('', $_).Password }
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" exec:java "-Dexec.args=server tls 5000"
```

In a client terminal, set the same password securely and start a TLS client using the generated truststore:

```powershell
$env:SYNQ_TLS_TRUSTPASS = Read-Host 'Enter the client truststore password' -AsSecureString | ForEach-Object { [System.Net.NetworkCredential]::new('', $_).Password }
& "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" exec:java "-Dexec.args=client --mode=tls" "-Dlanlink.truststore=client-truststore.p12"
```

The development script's default certificate is for localhost. Add the server LAN IP to the certificate SAN before a multi-device TLS demo, then trust that certificate on each client. Never claim real-device TLS setup from the loopback test alone.

## Honest feature boundary

Current networking features: TCP, UDP heartbeat/ping, classic multithreading, selector-based NIO, TLS, selective and broadcast chat, typing indicators, and in-memory history. Not implemented: rooms, server-side persistent history, delivered/read receipts, image/file/voice transfer, and automatic reconnect. The whole team should state this consistently during questions.
