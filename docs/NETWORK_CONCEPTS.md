# Networking concepts in SYNQ

## TCP/IP and application framing
Classic TCP carries ordered, reliable chat, typing, roster, and notice frames. `Protocol` adds a four-byte big-endian UTF-8 length prefix (maximum 64 KiB), so the receiver can reconstruct messages even when TCP divides a frame across reads or combines frames. Connections use TCP keepalive and disable Nagle buffering for chat responsiveness; clients give the initial TCP connect five seconds before showing a failure. The server validates recipient session IDs and generates message IDs and timestamps. A `MESSAGE_ACCEPTED` reply means the server queued the message for the selected sockets; it does not mean the recipient displayed or read it. Both server transports now limit live connections to 256 and reject additional connections.

## UDP
Clients send a session heartbeat and a separate ping to UDP port `TCP port + 1`. The server validates the session ID and checks that the packet came from the same IP address as that session's live TCP connection before returning `HEARTBEAT_ACK` and `PONG`; the client measures round-trip time. UDP is independent from chat, so a missing UDP reply does not stop TCP messaging. **Limitation:** UDP heartbeat expiry is not yet connected to a presence/offline broadcast; the TCP roster remains the source of online status. The IP check associates probes with the TCP peer but is not cryptographic authentication; TLS protects TCP only.

## Multithreading
Classic TCP and TLS use a bounded worker pool for clients, with a 256-connection limit and a bounded queue. Excess connections are closed with a server log entry. The client has separate network reading and serialized writing so network waits do not block Swing's event thread. Tests open five clients concurrently and verify that every client receives each broadcast.

## Java NIO
`ChatServer.NioServer` uses non-blocking `SocketChannel`s and a `Selector`. Each peer keeps an input buffer for incomplete frames and a queue of output buffers for partial writes. The integration suite exercises multiple clients and fragmented incoming frames. The OS-dependent partial-write case is implemented but not deterministically forced by the tests.

## TLS
TLS mode encrypts TCP traffic and permits TLS 1.2/1.3. Clients use a configured truststore and hostname verification. Integration tests use an ephemeral local certificate, accept trusted TLS clients, and reject an untrusted certificate and a plaintext client. This demonstrates local transport behavior; production certificate issuance and multi-device certificate setup are deployment tasks.

## Addressing and privacy
`InetAddress` resolves the server host; the server can bind to a chosen address or all interfaces (`0.0.0.0`). A LAN client connects to the server laptop's LAN IP. Server-issued UUIDs, not display names, identify sessions and route selected-recipient messages and typing events. Chat history remains in client memory.

## Not implemented
Rooms, persistent chat storage, delivered/read receipts, file/image/voice transfer, and automatic reconnect are not implemented. After a connection drop, the client returns to its connection screen with the last server settings saved, and the user can connect again manually. They must not be presented as working networking concepts in a demo.
