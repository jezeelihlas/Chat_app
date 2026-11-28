package com.lanlink.protocol;

/**
 * Every SYNQ frame type, in one place.
 *
 * TCP services (chat 5000, TLS auth 5443, file 5002) send text frames with the 4-byte length
 * prefix from {@link Protocol}; UDP (5001) and multicast (230.0.0.50:5003) send one frame per
 * datagram. Fields are TAB-separated; user text (names, messages, file names) is Base64URL
 * ({@link Protocol#enc}). "C→S" = client to server, "S→C" = server to client.
 *
 * <pre>
 * CHAT CONNECTION (TCP 5000: NIO default; also `server tcp` / `server tls`)
 *   C→S JOIN            name token              token from LOGIN; required by the NIO server (M5).
 *                                               name = username or "username#label"; tcp/tls modes ignore the token
 *   S→C IDENTITY        sessionId
 *   S→C USERS           (sessionId name status)*  roster, batched every 500 ms; status online|away (M2)
 *   C→S ANNOUNCE_REQUEST text                     admin only: multicast a LAN notice (M5 role + M2)
 *   S→C NOTICE          text
 *   C→S CHAT            text (recipientId+ | *)
 *   S→C CHAT            messageId senderId senderName timestamp text (recipientId+ | *)
 *   S→C MESSAGE_ACCEPTED messageId recipientCount     server queued the message
 *   S→C DELIVERED       messageId recipientCount     all recipient copies written to their sockets (M1, ✓)
 *   C→S READ            messageId                     recipient displayed the message (M1)
 *   S→C READ            messageId readerId            forwarded to the sender (M1, ✓✓ when all have read)
 *   C→S TCP_PING        n                             probe after a client read timeout (M1)
 *   S→C TCP_PONG        n
 *   C→S TYPING_START    (recipientId+ | *)
 *   S→C TYPING_START    senderId senderName (recipientId+ | *)
 *   C→S TYPING_STOP
 *   S→C TYPING_STOP     senderId
 *   C→S LEAVE
 *   S→C ERROR           text
 *   S→C FILE_OFFER      transferId senderId senderName fileName size sha256   a file is waiting on the file service (M3)
 *
 * TLS AUTH SERVICE (TCP 5443, every frame encrypted by TLS; one request per connection) (M5)
 *   C→S REGISTER        username password
 *   S→C REGISTERED      username
 *   C→S LOGIN           username password nonce timestampMillis
 *   S→C LOGIN_OK        token expiresAtMillis role(USER|ADMIN) username
 *   S→C AUTH_ERROR      reason                        wrong password, replayed nonce, stale timestamp...
 *
 * FILE SERVICE (TCP chat port + 2 = 5002; pool of 4 worker threads; one transfer per connection) (M3)
 *   C→S UPLOAD          token senderSessionId recipientSessionId fileName size sha256
 *   S→C UPLOAD_READY    transferId                    a worker picked the job; client streams `size` raw bytes
 *   S→C UPLOAD_OK       transferId sha256             server recomputed SHA-256 and it matched
 *   S→C UPLOAD_FAILED   reason                        too large (> 20 MB), bad token, recipient offline, checksum mismatch
 *   C→S DOWNLOAD        token transferId
 *   S→C FILE            transferId fileName size sha256   followed by `size` raw bytes; receiver verifies SHA-256
 *   S→C DOWNLOAD_FAILED reason
 *
 * UDP HEARTBEAT / PING (chat port + 1)
 *   C→S HEARTBEAT       sessionId seq             seq = 1, 2, 3... per session (M2)
 *   S→C HEARTBEAT_ACK   seq received missed outOfOrder   server's loss counters (M2);
 *                                               a non-numeric id gets the old 2-field reply
 *   C→S PING            pingId sessionId
 *   S→C PONG            pingId
 *
 * MULTICAST GROUP 230.0.0.50:5003 (UDP, TTL 1) (M2)
 *   S→* ANNOUNCE        serverName ipv4 authPort chatPort filePort    every 2 s
 *   S→* LAN_NOTICE      noticeId from text timestamp                  sent twice; clients drop repeats
 * </pre>
 */
public final class Frames {
    private Frames() { }

    // M1 – TCP reliability
    public static final String DELIVERED = "DELIVERED";
    public static final String READ = "READ";
    public static final String TCP_PING = "TCP_PING";
    public static final String TCP_PONG = "TCP_PONG";

    // M5 – TLS auth service
    public static final String REGISTER = "REGISTER";
    public static final String REGISTERED = "REGISTERED";
    public static final String LOGIN = "LOGIN";
    public static final String LOGIN_OK = "LOGIN_OK";
    public static final String AUTH_ERROR = "AUTH_ERROR";

    // M2 – UDP and multicast
    public static final String ANNOUNCE = "ANNOUNCE";
    public static final String LAN_NOTICE = "LAN_NOTICE";
    public static final String ANNOUNCE_REQUEST = "ANNOUNCE_REQUEST";
    public static final String HEARTBEAT = "HEARTBEAT";
    public static final String HEARTBEAT_ACK = "HEARTBEAT_ACK";

    // M3 – file service
    public static final String UPLOAD = "UPLOAD";
    public static final String UPLOAD_READY = "UPLOAD_READY";
    public static final String UPLOAD_OK = "UPLOAD_OK";
    public static final String UPLOAD_FAILED = "UPLOAD_FAILED";
    public static final String DOWNLOAD = "DOWNLOAD";
    public static final String FILE = "FILE";
    public static final String DOWNLOAD_FAILED = "DOWNLOAD_FAILED";
    public static final String FILE_OFFER = "FILE_OFFER";
}
