# Security policy

## Supported versions

Use the latest official release for your platform:
[Weave Next for Android](https://github.com/sundaysebasidian-byte/weave-client/releases/latest)
or [Weave for Windows](https://github.com/sundaysebasidian-byte/weave-client/releases?q=windows-v&expanded=true).
Choose a stable release, not one marked *Pre-release*. The two platforms use
independent version numbers. Check the matching release tag and assets when
reviewing a binary. A later commit on `main` is not evidence that the
published binary has been tested against that change. Older APKs and unofficial
builds are not supported.

## Distribution boundary

The public build is intended to remain a local client: no Weave account,
hosted control plane, proxy relay, telemetry, crash-reporting service, bundled
node credentials, or silent app installation. Weave Next can check the public
GitHub release channel and verify a user-requested APK; Android handles installation
after the user opens the file. Windows checks a signed update feed and verifies
the installer before handing it to Windows for confirmation. GitHub and the
subscription, proxy, DNS, IP-quality, and LAN endpoints are outside Weave's
service boundary. See the
[local-open-source release profile](docs/LOCAL_ONLY_RELEASE_PROFILE.md) and the
[network endpoint inventory](docs/NETWORK_ENDPOINT_INVENTORY.md) before auditing
a release. This statement describes engineering scope and is not a legal or
"zero-log" certification.

## Reporting a vulnerability

Please do not open a public issue for a vulnerability, live subscription URL,
node credential, QR code, or exploit details.

If **Security → Report a vulnerability** is available, use it to send a private
report. If it is not available, open an issue titled “Private contact request”
without the vulnerability details or any private data, and wait for a private
reporting route before sharing anything. In private, include the affected version,
operating system and version, reproduction steps, impact, and a minimal redacted
sample if needed. Never include an unredacted personal subscription.

Maintainers should acknowledge a report within seven days. A fix date cannot be
promised for this volunteer project, but confirmed high-impact issues should be
handled privately until a patched build and advisory are ready.

The detailed threat model and release gates are in
[`docs/SECURITY.md`](docs/SECURITY.md).
