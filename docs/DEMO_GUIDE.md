# Manual demonstration checklist

A full rehearsal of every feature before the presentation. The timed per-member script is in [FIVE_MEMBER_DEMO_GUIDE.md](FIVE_MEMBER_DEMO_GUIDE.md), which also covers setup (`demo-env.ps1`, certificates, test files).

1. Run `& $mvn clean package` and confirm 47 tests pass (0 failures).
2. Start the integrated server: `& $mvn exec:java "-Dexec.args=server" "-Dsynq.admins=admin" "-Dsynq.demo.chunkDelayMs=10"`. The banner lists TLS login 5443, NIO chat 5000, UDP 5001, multicast 230.0.0.50:5003 and files 5002.
3. Start three clients. Check that each shows the server under **Servers on this LAN**. Create accounts `admin`, `alice` and `bob`. Then try a wrong password and confirm it says "Wrong username or password".
4. Selective messaging: alice → bob only (carol, if open, receives nothing), alice → bob + admin, then **Everyone**.
5. Receipts: alice's message shows ✓. Focus bob's window with alice's conversation open and alice's mark turns ✓✓. For a group message, ✓✓ appears only after every recipient has viewed it.
6. Typing: the indicator appears only for the selected recipients and clears 2 s after typing stops, on send, and on disconnect.
7. History: switch between conversations and back; history stays filtered by participants. Scroll up while messages arrive and the view stays in place.
8. UDP: the header shows RTT in ms. A client started with `-Dsynq.demo.udploss=20` shows "UDP loss ~20%" and the server prints `UDP LOSS` lines. A client started with `-Dsynq.demo.udploss=100` turns **Away** after 10 s and can still receive chat.
9. Multicast announcement: admin → **Announce**, and every client shows the banner. bob → **Announce** gives "Only admins…".
10. Files: alice → bob, five files at once. The 5th waits for a worker; all end "SHA-256 verified"; files land in `synq-downloads\bob\`; the server summary says "consistent". A 25 MB file is refused.
11. Race demo: restart the server with `-Dsynq.demo.unsync=true`, repeat the 5-file upload, and look for `LOST UPDATES` in the summary.
12. NIO: `loadbot 200` → the server monitor's `jvmThreads` stays flat. `server tcp` + `loadbot 200` → `jvmThreads` grows by about 200.
13. TLS: `replay-demo` shows the replay and the stale timestamp rejected. `Get-Content synq-users.db` shows only salt and hash. Wireshark shows TLS on 5443 and readable frames on 5000.
14. Errors: stop the server and the clients show "Connection lost". Log in with the server down: "Nothing is listening…". Address `10.255.255.1`: "Timed out connecting…". Address `no-such-host`: "Cannot find the server…".
15. Comparison modes still work: `server tcp` with `client --mode=tcp`, and `server tls` with `client --mode=tls` (needs `SYNQ_TLS_TRUSTPASS`).
16. Two laptops: follow "Two laptops" in the five-member guide (hotspot, firewall rules, certificate with `-LanIp`, clock sync).
