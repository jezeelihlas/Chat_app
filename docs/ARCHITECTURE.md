# Architecture

`Main` starts the Swing client or chosen server. `Protocol` handles the bounded, four-byte length-prefixed UTF-8 stream. The client connects with `Socket` or validated `SSLSocket`; the server selects classic thread-per-client, non-blocking `ServerSocketChannel`/`Selector`, or TLS `SSLServerSocket` with worker threads. All transports use the same protocol. UDP heartbeats continue separately on TCP port + 1.

On JOIN, the server assigns a UUID to the live session and returns it in `IDENTITY`. `USERS` carries UUID/name pairs; all internal message and typing routes use UUIDs, not names. The server creates each chat message ID and timestamp, validates the sender from its socket session, and routes it only to the selected recipient sessions plus the sender. No server history is kept.

`TYPING_START` contains selected session IDs or `*` for Everyone. The server tracks each sender's current target set, sends start/stop only to the relevant peers, updates changed selections, clears indicators at disconnect, and expires stale state after five seconds. In NIO mode expiry runs on the selector loop; classic and TLS modes use a scheduled worker.

Each client keeps a synchronized bounded `ChatHistory` of at most 500 unique delivered message IDs. It stores sender ID/name, recipient IDs, text, timestamp, broadcast scope, and direction. It is never transmitted. History views are filtered by stable participant sets: self plus one selected peer for direct chat, self plus the selected group for group chat, and broadcast messages for Everyone. Messages are sorted by timestamp when displayed. Changing the selected recipients only changes the view; it does not clear the session history.

The client connects, resolves hostnames and sends over TCP in a `SwingWorker`; a reader thread handles inbound frames and a single writer executor serializes outbound events. Swing updates run on the EDT. Swing timers debounce typing and expire local typing labels. History is cleared when the connection/session ends. NIO keeps per-channel partial input and queued output buffers and uses selection interests for reads and writes.
