# Weave privacy notice

**[简体中文（主要阅读版本）](PRIVACY.zh-CN.md)** · English

Last updated: 2026-12-03

This notice describes the local-first Android client in this repository. A
distributor that changes Weave, adds analytics, or operates a hosted service
must publish an accurate notice for that build.

## Distribution boundary

The public repository follows the `local-open-source` profile. Weave does not
operate accounts, a hosted control plane, proxy relays, a node marketplace, a
subscription service, advertising, analytics, or crash reporting. GitHub releases are
static source and build artifacts published by a maintainer; they are not a Weave
backend or a remote configuration channel. Weave does not silently install updates.

This boundary does not mean that all traffic stays on the device. A user-selected
subscription, proxy, DNS resolver, IP-quality service, destination, or LAN peer
can receive the data needed to complete that request. The current endpoint
inventory is documented in [`docs/NETWORK_ENDPOINT_INVENTORY.md`](docs/NETWORK_ENDPOINT_INVENTORY.md).
This notice is a technical description, not a legal conclusion or a promise that
any distribution method is exempt from local rules.

Windows x64 uses a separate static, signed GitHub release feed. By default it checks while the window is open, not minimized or hidden in the notification area. Automatic checks can be disabled without disabling manual checks. Installation requires your confirmation. Neither the feed check nor the download sends your subscriptions, routing rules, device identifiers, or diagnostics. See the endpoint inventory for timing and hosts.

## What stays on the device

Trusted Wi-Fi pausing, Tasker control, app lock, dynamic shortcuts and per-node traffic recording are off by default. Control grants are per app and separate from read-only status. Authorized apps can connect, disconnect, switch to an existing exit and request updates of enabled remote subscriptions. App lock uses system authentication. Weave receives no biometric data or device credentials. Widget exit names and speeds, shortcut names and notifications remain visible outside the lock. Disconnect deadlines stay local.

Per-node statistics keep local identifiers and newly observed attributable traffic increments for 1, 7 or 30 days. CSV exports may show route types, rule categories or node names. Core log exports can include the local time your phone received each entry, severity, protocol, destination port, rule type, route category (proxy, direct or blocked) and error category. Weave omits unrecognized fields and never includes raw log messages. You can preview files before choosing a destination and control any external copies.

New app reminders are off by default. When enabled, Weave checks visible launcher apps and installation times locally on open. A local checkpoint and notification token support these reminders. Rule exports contain the rule predicates, which can reveal domains and networks. They omit node and subscription data. Wi-Fi sign-in uses Android’s network status and settings. If you confirm a VPN pause, traffic can leave the VPN until it reconnects.

Connection guard keeps the VPN process ID, session start, boot count and the causes, times, durations and recovery methods of up to ten recent interruptions in a local file excluded from backups. It checks Android exit records for Weave’s own VPN process. It does not save OS traces, hostnames or packet contents in this file. Manufacturer guidance is selected locally. Clearing app data removes these records.

Weave does not operate an account, analytics, advertising, crash-reporting, or
traffic-logging service. Subscription URLs and payloads are encrypted with an
Android Keystore key. Runtime configuration is created in app-private storage
and removed when the VPN stops. Application routing rules, DNS preferences, and
the VPN disclosure acknowledgement are stored locally and excluded from Android
backup.

Node aliases, individual exclusions, multiplier limits, backup node settings and the last backup switch stay on this device. Switching relies on failed connections without additional probes. Node links and QR codes contain credentials and require confirmation before display. Copied links are marked sensitive but apps with clipboard access may still read them.

Optional node check history is off by default. If enabled from a node’s check history, Weave locally keeps only completed manual check counts, successful measurements, median delay, timestamps, transport category (Wi-Fi or mobile when known), and hashed local node IDs for 1, 7 or 31 days. The node stability report is calculated on this device from this history only. This history never initiates a probe, is not backed up or exported, and can be cleared for all nodes or disabled at any time on this device.

Optional **Network & privacy → Link history** records only while Weave is visible. Each state change stores the minute, the default network type Android reports (such as Wi-Fi or mobile) and whether Android validated connectivity. No SSID, BSSID, IP, domain, packet contents, location, or Wi-Fi scan is collected for this history. The chart counts observations, not traffic or time online; it cannot show what a network operator logs. At most 64 entries are kept in app-private no-backup storage, with entries older than seven days pruned on use. Nothing is sent. Clear the entries or turn recording off to erase the archive.

Live QR scanning requests the camera only after the user chooses Scan. Camera frames are
decoded on the device, are not photographed or saved, and are not uploaded. Analysis stops
when the scanner closes or the app leaves the foreground. After a code is accepted, a
subscription URL can be fetched by the normal user-initiated import workflow.

If you enable trusted Wi-Fi sharing or VPN pausing, Android may ask
for precise location permission to reveal that access point's Wi-Fi identity.
Weave stores the selected SSID, BSSID and security type locally in encrypted
storage separately for each setting. It does not obtain GPS coordinates or upload the access
point identity. Missing identity suspends sharing and prevents automatic VPN
pauses. Traffic goes direct during a VPN pause. If you connect manually,
Weave skips automatic pauses for that session until you leave the access point.
Access point identifiers stay out of logs, diagnostic reports and backups.

In personal-hotspot mode, a pairing QR contains a temporary proxy address and credentials. Anyone who can reach that hotspot and holds a copy can use it until expiry or revocation. A device label is a reminder, not proof of hardware identity. This QR is not the encrypted file-transfer link described below.

**Hotspot sharing without setup** (Android 13 and later, off by default) needs permission from you through Shizuku, or root access. Weave uses it only to start a helper process that turns the system hotspot on and off, reads the hotspot's name and password, lists connected devices and, when you choose to, blocks one. All traffic from devices on the hotspot passes through the Weave core on this phone and leaves through the exit you choose. The hotspot name, its password and the devices' MAC addresses are shown only while the page is open. Weave does not store, log or upload them; Android itself keeps the list of blocked devices.

To implement routing, the Android VPN process can access packet metadata, DNS
requests, the local UID/package attribution of a connection, and the proxy rule
that matched it. Weave does not upload that information to a Weave
server.

**App connection observations** start only when you tap Start recording on Android 10 or later. For up to two minutes, including while you switch apps, Weave uses local tunnel callbacks and samples active tunnel sockets while the screen is interactive. Android checks socket ownership using numeric addresses. Only the UID, protocol, destination port and time are kept in memory (up to 64 observations). No addresses or content are saved or uploaded. Clear records empties the list while recording continues. Stopping, leaving the recording page, disconnecting or reaching the time limit clears the session. Short connections may be missed. A configured exit is a preview of saved rules.

**Network records** are off by default and start only when you tap Start recording. While recording, the core keeps in memory the last 500 closed or failed connections (app, destination name or IP, port, rule, node, duration and traffic) and the last 500 DNS lookups (name, resolver, time taken and result). Recording continues after you leave the page. While Live connections is in the foreground, Weave can use existing Fake-IP answers to check socket ownership with Android. This check never starts recording or sends a DNS query. These records are never written to disk, backed up or uploaded, and no message content is kept. They are erased when you tap Stop and clear, disconnect the VPN, or the VPN process ends. Rule match counts are kept in memory by the core and reset when the configuration is reloaded.

**App access and limits** apply only to apps you set up. Weave stores the package name, the conditions, the limit, the bytes used in the current period and which reminder was shown. It does not store the addresses contacted. Removing a limit deletes its usage during the current or next connection. Conditions use the screen and lock state and whether the current network is metered. Only after you turn on "Block while in the background" for an app and grant usage access in Android settings does Weave read Android's log of screens opening and closing, while the VPN is connected and the screen is on, to tell whether that app is on screen. The log covers other apps too; it is used in memory only and is not stored or uploaded. If you withdraw the access, apps with this setting stay blocked until you grant it again or turn the setting off.

**Node failure counts**: while connected, the core counts in memory, for each node, the failures since its last response, the number of different destinations and the times, so that the home page can say the node is unreachable. It sends no checks and neither saves nor shows destinations. The counts end with the VPN process. **Node alerts** use the same counts and are off by default; only when they are on does Weave send notifications, which show the node name.

**App packet capture** runs only after you choose an app and tap Start capture. It ends at the size or time limit, when you stop it, or when the VPN reconnects. The file contains the addresses and ports the app contacts and any unencrypted content; HTTPS is not decrypted. Apps that share a system ID are captured together. One file is kept in app-private storage, is not backed up or uploaded, and stays until you delete it or start another capture. You choose where to export it, and exported copies are yours to manage.

**Diagnostic reports** are created on the device and leave the app only when you copy or share them. They contain versions, counts, error types, timings and the check result. They contain no host names, IP addresses, apps, rule contents, node names or subscription names.

## Weave Next app updates

Official Android ARM64 builds of Weave Next check the repository's public GitHub
Releases list when opened, at most once per 24 hours by default. Turn this off in **Settings →
About → App updates**. You can still check manually. The setting and check time
are stored on the device. Requests to GitHub and its release asset host reveal
the request’s network exit IP and ordinary HTTP metadata, not subscriptions,
routing rules, device identifiers, or diagnostic reports. No Weave server receives
these requests.

An APK is downloaded only when you select **Download and verify**. The verified
file stays in Weave’s private cache. **Install update** hands it to Android’s
package installer, which asks you to confirm every installation; Weave requests
the install-apps permission only for this, and Android asks you to allow it once.
You can instead save the APK through Android’s file picker and install it from
Files. If you choose a cloud-backed folder in the system picker, that provider
may store the file.

## Network parties selected by the user

When used, Weave connects to parties outside this project:

- subscription URLs imported by the user. Text from the selection menu is parsed locally and downloads require confirmation. The system photo picker grants access to selected images for on-device QR decoding.
- A custom User-Agent is scoped to the subscription host and port. A retry via the current Weave tunnel can expose the subscription domain to the proxy provider. Automatic proxy retry is off by default. Enabling it allows a direct attempt while Weave is connected, which can reveal the physical network’s public IP to the provider, followed by a tunnel retry on connection failure. A manual retry applies only once.
- public lists for Service routing, downloaded from the `MetaCubeX/meta-rules-dat` repository on
  GitHub only when you tap Update. GitHub can see your exit IP and ordinary HTTP metadata, but not
  the categories or exits you chose. The lists that ship with the app need no download;
- HTTPS node-provider URLs explicitly referenced by an imported subscription, fetched only
  during import/update (at most 16 providers and 5 MiB combined); rule-provider URLs are not
  fetched, and a failed child fetch leaves the previous encrypted subscription untouched;
- proxy servers and destination services selected by the user's configuration;
- the configured DoH or DoT resolver, and plaintext bootstrap DNS used to resolve
  encrypted DNS server names. The default bootstrap servers are `223.5.5.5` and
  `119.29.29.29`; the alternative is `1.1.1.1` and `9.9.9.9`. Bootstrap queries
  can reveal the resolver hostname to the local network; encrypted DNS is not
  a claim that every DNS request traverses a proxy or that no leakage is possible;
- Mihomo health checks use `www.gstatic.com/generate_204` by default. Automatic groups can use a user-selected HTTPS endpoint and interval. The endpoint sees the exit IP and request timing. Use a public HTTP 204 endpoint without identifying information in the path.
- A DNS lookup sends the entered domain through the active core. The optional watch runs up to 12 lookups, ten seconds apart while the screen is active. Results are kept in memory for this page only. Usage refresh sends one HTTPS HEAD request per selected source, including each enabled subscription for a batch refresh. A service comparison checks the selected site through up to three candidates. The UDP indicator counts live flows with measured bytes in both directions at the selected terminal and sends no test traffic to a game server.
- WebDAV is optional. A manual exchange lists the selected HTTPS directory or transfers encrypted snapshots. It does not save credentials. If you separately enable six-hour sync on unmetered networks, Weave encrypts the WebDAV credentials and backup password with Android Keystore on this device. Android chooses the actual run time. The job uploads changed backups and checks for a new encrypted copy from another device. Downloads are authenticated and staged locally for your review. No remote changes are applied automatically. Turning sync off deletes the saved credentials and staged copy. The server can see login details, filenames, sizes, times and the IP. Use separate passwords. Backups may include subscription order, hidden keywords, custom User-Agent values, refresh intervals, network scenes, test URLs and persistent application and domain rules. They exclude proxy retry consent, trusted Wi-Fi identifiers, temporary rules, sync credentials and measurement history.
- **Find the problem** runs only when you tap Check, or a stretch of the path on the diagnostics page. It resolves and connects to the domain or IP you enter (on the diagnostics page always `www.gstatic.com`), following your current rules. Port 443 gets a TLS handshake and port 80 one HTTP `HEAD` request. When a proxy node is used, `www.gstatic.com/generate_204` is also contacted through it. Results stay in memory.
- **Network measurements** run only when you tap Start, and stop when you cancel or close the page. Results are kept only in memory while the page is open. Every endpoint sees the exit IP of the line you chose; on a direct line that is your real public IP.
  - Compare lines sends 10 HTTPS `HEAD` requests per line to `www.gstatic.com` or the site you enter.
  - Batch downloads use the same Cloudflare endpoint. Selected nodes share one download budget, excluding protocol overhead. Metered and unknown networks require confirmation.
  - Entry comparisons use the existing Netflix, Facebook and Disney+ addresses through selected nodes. They measure entry response times only, without checking account or playback rights.
  - Download and upload speed uses `speed.cloudflare.com` or your own server, up to 10, 50 or 200 MB in each direction. Uploads contain generated bytes, never your data.
  - UDP, QUIC and NAT contacts `stun.cloudflare.com` and `stun.l.google.com`, or only the STUN server you enter, and makes a QUIC handshake with `www.cloudflare.com`. STUN servers see and return the public address and port.
  - TLS certificate check makes a handshake with the site you enter. No page is requested.
  - Route trace and MTU sends pings directly from your local network, outside the proxy, to the site or node server you choose. The target and the routers on the way see your real IP address.
  - Speed and STUN addresses you enter are stored on this device.
- public HTTPS IP-quality endpoints (`api4.ipify.org`, `api6.ipify.org`, `ipwho.is`,
  `www.cloudflare.com/cdn-cgi/trace`, `cp.cloudflare.com/generate_204`, and
  `www.gstatic.com/generate_204`) only when the user taps “IP 质量检测”. These endpoints see the
  network exit used for each request (possibly direct) and may return IP, region, ASN and security-label metadata. Weave
  keeps the report in memory and does not send it to a Weave service;
- common-site reachability endpoints (`x.com`, `www.tiktok.com`, `www.youtube.com`,
  `www.google.com/generate_204`, `chatgpt.com`, `claude.ai`, `www.netflix.com`,
  `www.facebook.com` and `www.disneyplus.com`) when the user runs the full
  “网络与隐私检测” while the VPN is connected. Weave sends a small HTTPS `GET` with a byte-range,
  records only status and round-trip time, and does not read or retain page content. A site can
  still see the exit for its request, and a 401/403/429 means the service responded but may require
  login, region access or rate-limit clearance;
- in node recommendations, an explicit HTTPS check can separately contact `chatgpt.com` or `claude.ai` through the candidate. No account or login is sent.
- on Windows, the speed test you start uses `speed.cloudflare.com`, up to 140 MB in total;
- on Windows, a rule list is downloaded from the HTTPS address you enter, only when you add it, change its link or press Update list;
- an optional download from `speed.cloudflare.com` on request. The default is one 1 MiB sample. The user can disable sampling or choose two or four samples. Each has an eight-second deadline. The service sees the exit IP. Response bodies are discarded. Recommendations use attributed rates in memory for up to 15 minutes.
- the browser WebRTC check asks `stun.cloudflare.com` for the public address, as a web page would. Candidates stay in memory;
- the leak test contacts `ipify.org`, `stun.cloudflare.com` or `stun.l.google.com`, and `1.1.1.1` through the tunnel, and sends one DNS query for a Google test name. To learn which address must stay hidden, it also contacts one of those STUN servers once outside the tunnel; that server sees your real public address. It runs only when you start it, and results stay in memory;
- independent diagnostic pages (`dnsleaktest.com` and `browserleaks.com`) open in your system
  browser only when you tap an external test. The sites follow their own privacy practices and may
  see your browser's IP address and test data. The results are for that browser, whose route may
  differ when you use per-app routing. Weave does not read or store these results;

Those parties have their own privacy practices. A subscription provider or
proxy operator may observe the source IP, connection timing, destination
metadata, and traffic that is not independently end-to-end encrypted. Weave
does not make an unsupported “zero knowledge” claim about third-party nodes.

## Local-network transfer

LAN transfer starts only after a user action, expires after one successful read
or five minutes, and carries AES-256-GCM ciphertext. The encryption key is in
the fragment of the `weave://` link and is not sent in the HTTP request. Anyone
who obtains the complete QR code or link before expiry can import its contents.

While Weave Share is on and connected, the phone serves a setup page for
receiving devices on port 7892 and answers only requests to its local-network
addresses. The page address contains a key derived from the sharing username and
password, and the page ends together with them. The page, the Apple profile and
proxy authentication travel over the local network as plain HTTP, so share only
on networks you trust. Weave keeps no record of the devices that open the page.

## Permissions

- `INTERNET` sends app traffic, including the documented public GitHub release check.
- `USE_BIOMETRIC` supports optional app lock.
- `ACCESS_NETWORK_STATE` handles network loss and Wi-Fi/mobile transitions. The diagnostics screen also reads a local snapshot of the app’s default network: whether Android reports a VPN transport, local IPv4/IPv6 addresses, and the number of configured DNS servers. This sends no packets and retains no raw addresses.
- `FOREGROUND_SERVICE` and its special-use subtype support the active VPN service.
- `FOREGROUND_SERVICE_SPECIAL_USE` keeps an active VPN visible and stable.
- `POST_NOTIFICATIONS` displays VPN state where the Android version requires it.
- `CAMERA` is requested only for user-selected live QR scanning; frames are decoded
  locally and not saved or uploaded.
- `RECEIVE_BOOT_COMPLETED` preserves the user's optional scheduled subscription
  refresh job across reboots. Automatic refresh is disabled by default; enabling
  it permits background HTTPS requests to the selected subscription providers.
- `PACKAGE_USAGE_STATS` is used only by "Block while in the background". It is not granted
  by default; only the user can turn it on in Android settings, and can take it back.
- `BIND_VPN_SERVICE` protects the non-exported VPN service.

China-direct routing is enabled by default in rule mode. Matching domestic and
local-network traffic uses a direct outbound rather than a proxy node. This is
different from excluding an application from the VPN interface; the optional
Direct-app VPN bypass setting is off by default. Global proxy mode ignores saved
application rules and China-direct routing; it uses the default outbound after
any applicable policy rules. Direct mode selects direct egress. A user can also
explicitly select a direct default outbound. The privacy report distinguishes
saved settings from locally confirmed connection/system state, not the result
of an external packet capture or proof that no bypass exists.

Weave does not request `QUERY_ALL_PACKAGES`; it lists only applications with a
launcher entry for the application-routing picker. The same on-device list can identify a small,
fixed set of known compatible proxy clients. Migration starts only after the user confirms a source
and selects that client's exported file in Android's system file picker; Weave cannot read another
application's private storage and does not modify the source application.

## Deletion and reports

When the content changes, one previous encrypted version stays on the device for rollback. After deletion, undo data including encrypted content and references stays in memory for up to 10 seconds or until the process exits.

Deleting a subscription removes its encrypted payload, URL, node metadata, and
affected references from the app's local storage. Uninstalling Weave removes its
application data according to Android platform behavior.

Do not post live subscription links, QR codes, node credentials, or traffic logs
in a public issue. Use GitHub private vulnerability reporting for security
problems as described in [`SECURITY.md`](SECURITY.md).

**Optional local evidence.** Connection Insight is off by default. It counts only changes between visible foreground connection samples. Local history contains dates, bytes, observed row appearances and fixed route/rule categories. A separate opt-in adds opaque local node identifiers. It does not contain destinations, app identifiers, connection IDs or rule contents. Appearances are not every connection, rule match or rejection. Turn it off to clear the archive. Expired days are pruned on access, and extending retention never restores expired days. Copied summaries contain only dates and counts.

The private Hosts draft remains in memory and does not query, save, or apply DNS settings. A completed built-in resolver comparison can be saved manually; only its time, preset, transport and measured answers/attempts are stored, capped at 12 runs and seven days. Neither archive is backed up or automatically shared.
