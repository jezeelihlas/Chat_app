# Manual demonstration checklist
1. Run `mvn clean test` and `mvn clean package`.
2. Start classic mode and connect five clients using localhost.
3. Select one recipient; send a message and confirm only that person and the sender receive it.
4. Select two recipients and repeat; then choose Everyone and confirm all receive the broadcast.
5. While typing, confirm selected recipients see the indicator; stop typing for two seconds and confirm it clears.
6. Change recipients while typing; confirm the old recipients lose the indicator and the new ones see it.
7. Send while typing and disconnect while typing; confirm indicators stop.
8. Send several messages, switch the recipient selection, and switch back; confirm the in-session conversation remains with correct history filtering.
9. Scroll up during new messages; confirm the view stays in place until returning to the bottom.
10. Restart the server in NIO mode and repeat the message and typing checks.
11. Generate the development certificate, start TLS mode, connect a trusted TLS client, then check an untrusted certificate is rejected.
12. For a second laptop, allow TCP 5000 and UDP 5001 through the firewall and connect using the server's LAN IP.
13. Observe UDP heartbeat logs. Press Ctrl+C in the server terminal to stop.
