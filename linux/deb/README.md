# CI-only Debian development packaging

This does not publish a release, sign a binary, create a package feed, install software on a user's computer, or include any real proxy core. It builds the existing native development preview with its default feature set (explicitly excluding the isolated core fixture), in the release profile with stripped symbols, on official free standard native x86_64 and ARM64 GitHub runners. It creates only ephemeral test packages numbered 0.1.0~ci1 / 0.1.0~ci2, one from exact independently accepted d753001 and one from the current commit. The reserved `example.invalid` maintainer address explicitly denotes the CI fixture, not a production package contact. Any formal distribution requires separate licensing, real maintainer/contact, signed packaging and release approval.

The package builder derives its Depends field through the distribution's actual `dpkg-shlibdeps`, installs a freedesktop launcher and existing project icon, and validates desktop-entry syntax. The new factual AppStream metadata is CC0-1.0 while the code remains GPL-3.0-or-later; the complete existing license is included in Debian's canonical copyright file. Build identity is runtime data under /usr/share/weave-linux-prototype, not optional documentation. This conforms to the official Debian container documentation exclusion which retains copyright files; the workflow does not change its dpkg filtering policy. It carries a source commit and binary SHA-256 identifier. No maintainers scripts, root-service files, system network configuration or optional core binaries are included. Package files are root-owned in the archive; the application itself runs under a dedicated unprivileged account.

An official pinned Debian image contains only standard runtime and validation packages. In a disposable, external-network-disabled container, root is used solely for dpkg installation/removal and preparation of a private unprivileged account. The actual application executes as that account in separate private XDG/D-Bus/X11 sessions. The test validates the installed package bytes and local metadata, actual launcher and visible desktop window, distinct actual old-to-new binary upgrade, original synthetic local catalog/appearance bytes preserved, and package-owned files removed on uninstall with private data retained. Three same-renderer native startup/idle resource samples per candidate are recorded; they are not physical GPU or production VPN performance claims. No package artifact is publicly uploaded.

References: [Debian dpkg-shlibdeps](https://manpages.debian.org/bookworm/dpkg-dev/dpkg-shlibdeps.1.en.html), [dpkg-deb](https://manpages.debian.org/bookworm/dpkg/dpkg-deb.1.en.html), [Freedesktop AppStream metadata](https://www.freedesktop.org/software/appstream/docs/sect-Metadata-Application.html), [metadata validation](https://www.freedesktop.org/software/appstream/docs/chap-Validation.html). The actual AppStream metadata is checked offline inside the test image, and the application metadata explicitly identifies the development preview.

### Exact private package/source concordance

The prior development upgrade fixture predates these Debian packaging templates.
Its historical binary source and icon/license are taken from that exact earlier
source, while the current packaging metadata wraps it for the isolated upgrade
test. BUILD-ID now records these two source identities separately, along with
the literal source epoch and binary SHA-256. The current package has the same
binary and packaging source, while the previous fixture has a different binary
source but the same current wrapper. It is not a claim of a historical released
Debian package.

Each architecture's existing native package job now independently stages each
of the already-built previous/current ELF inputs twice, normalizing filesystem
owner/mode/mtime and explicit source epoch. The two .deb outputs per exact
input must be byte-identical. This is repeated **packaging**, not an independent
reproducible Rust build or a cross-machine reproducibility guarantee. The
package verifier reads the ar/tar contents without extracting or executing
anything, checks exact six-file payload and directory roster, root ownership,
modes, timestamps, binary bytes/ELF architecture, exact current packaging
metadata and binary-source icon/license, complete BUILD-ID and MD5 compatibility
manifest. SHA-256 binds the input binary and final package; MD5 is not a security
signature. A deliberately mismatched source ID must fail. Actual isolated
dpkg install/upgrade verifies the installed identity and preserves existing
local data; generic helper, core, service, extension or credential payloads
are not admitted. All existing private package/optional-core acceptance gates
remain. The repeat files are discarded after exact comparison; no public
binary upload, signing key, repository feed or distribution is added.
