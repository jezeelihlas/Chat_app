# Member responsibilities and viva guide

## Member 1 — TCP/IP and selective routing
Classes: `ChatServer`, `Protocol`, `ChatClient`. The server assigns session UUIDs and routes private, selected-group, broadcast, and typing frames over TCP sockets. Demonstrate a private message with a third client watching; the unrelated client receives nothing. TCP delivers an ordered stream; the frame prefix restores message boundaries and the UUID selects the recipient.

## Member 2 — UDP heartbeat and RTT
Classes: `ChatServer.heartbeatLoop`, `ChatClient.startHeartbeat`. Clients send heartbeat and ping datagrams to TCP port + 1. The server acknowledges valid session heartbeats and responds to pings; the client measures round-trip time. UDP failure does not disconnect TCP chat. Heartbeat expiry does not yet update roster presence, so describe this as a heartbeat mechanism, not complete presence tracking.

## Member 3 — Multithreading and typing indicators
Classes: `ChatServer` classic/TLS workers, `ChatClient` reader/writer, `ChatHistory`. Demonstrate five concurrent clients, typing, the two-second stop timer, and disconnect cleanup. The server uses bounded client workers; network reads and writes happen separately from Swing UI updates.

## Member 4 — Java NIO
Classes: `ChatServer.NioServer`, `NioPeer`. Demonstrate with `server nio 5000`; send a private chat and typing event. A selector watches non-blocking channels; input buffers retain incomplete frames and output queues retain unwritten data. Tests cover fragmented reads and concurrent clients; OS-driven partial writes are not deterministically forced.

## Member 5 — TLS
Classes: `ChatServer` TLS setup and `ChatClient` truststore setup. The local integration test accepts trusted TLS clients and rejects an untrusted certificate and plaintext client. For a live demo, generate development key/trust stores, configure a certificate whose SAN matches the server host, and configure each client truststore. Explain that local integration coverage does not establish production or multi-device certificate readiness.

## History privacy and feature limits
`ChatHistory` holds up to 500 unique delivered messages in client memory. No history request or persistence exists on the server. Rooms, delivery/read receipts, file/image/voice transfer, and automatic reconnect are not implemented. A server acceptance acknowledgement only confirms that the server queued the message for selected recipients.
