# Offline appearance exchange (Android)

Settings → Appearance & language → Exchange appearance transfers only the current color palette. It does not use the VPN, LAN discovery, a relay, an account, or profile backups.

1. Choose **Receive a palette**, copy the request to the sender, and keep the receiver dialog open.
2. On the sender choose **Send my palette**, paste the request and sign the reply. Give the reply to the receiver. Weave never reads the clipboard automatically.
3. On the receiver, preview the change. On first use, compare the displayed fingerprint directly against the sender's screen (never through the message carrying the reply), then enter the final group shown on the sender. An accepted sender's full fingerprint is pinned. **Forget sender** clears the pin and invalidates outstanding previews.
4. Applying requires a tap even from a verified sender. If the current palette no longer matches the preview, the write is blocked. Close and start a new exchange. This guards the one field in the preview, not revisioned sync.
5. The result dialog lets you restore the previous palette if the accepted palette is still current.

The copied text is signed, **not encrypted**; whoever receives a reply can read the palette and link it to the installation's public signing key. Do not share it publicly if correlation matters. Replies do not include addresses, subscriptions, endpoints, device names, credentials, routing settings, or connection settings. A request has 192 bits of randomness, expires when its dialog closes, and is single-use. Replies bind the request, palette, key and protocol domain with P-256 ECDSA/SHA-256. Android Keystore retains the private key; hardware backing is not assumed.

## Local Tasker status

Settings → Security → Tasker connection status lets you explicitly allow the installed `net.dinglisch.android.taskerm` package to read one field. Leave the grant off unless you trust the installed app; package identity is not vendor attestation. Use **Copy URI** and query column `state` without filters or sort. The value is one of `disconnected`, `connecting`, `connected`, `recovering`, or `unavailable`. This is tunnel state, not a guarantee of internet access. The grant can be revoked immediately and is not persisted across reboot. No start/stop, profile changes, diagnostics, remote access, schedules, or automation triggers are provided.
