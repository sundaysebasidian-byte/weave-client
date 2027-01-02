# Private Linux source handoff (development acceptance, not a release)

This dedicated workflow is separate from the ordinary Debian packaging and
runtime integrity jobs. It is triggered by source-handoff tooling changes,
not every unrelated Linux UI edit, and can be explicitly run again for a
future authorized release candidate. It uses the existing standard native
AMD64/ARM64 GitHub runners without signing, credential access, third-party
core binaries, artifact publication or production network configuration.

The exact current Git Linux source and project LICENSE are archived; Cargo
vendors the locked official crates.io sources using versioned directories.
Only the expected crates.io replacement configuration is admitted and
rewritten to a portable relative vendor directory. The inventory records
each actual vendored package/version, manifest and Cargo checksum metadata,
declared license expression or file, locally included license/notice text
hashes, and whether the package is in the default native resolved graph.
The project LICENSE is included. Absence of locally included license text is
reported, not silently asserted to meet third-party obligations. The
inventory is evidence for later review, not legal advice or a determination
of corresponding-source/GPL compliance for distribution.

The private source archive contains the exact Linux source, vendored source,
portable configuration and inventory, plus a SHA-256 file manifest. It is
relocated to a different temporary root and all enumerated file hashes are
rechecked. An initially empty separate Cargo HOME and target directory then
perform a fresh default-feature release compilation with Cargo offline and
locked flags. This demonstrates Cargo dependency source closure on the
existing native system toolchain (not an air-gapped OS build or portability
to arbitrary systems). The original same-run binary and relocated rebuilt
binary digests are reported, equal or different; equality on these runners
would not establish general independent reproducible compilation.

The actual rebuilt binary is assembled into a private development Debian
package and verified with the exact R37 package/source concordance checks.
The pinned Debian network-none acceptance installs that package, verifies
its actual identity, launches the normal installed desktop via the existing
rootless GIO/keyboard-close harness, and removes the package. No core binary
is installed or executed in this source handoff. The source archive and
its build scratch are removed in the disposable runner after verification;
no source or binary artifact is publicly uploaded.

## Production gates not closed here

Real endpoint/protocol/credential handling, secure production configuration,
ordinary opt-in core execution and OS routing/TUN privileges, broader
distribution/compositor and physical device testing, source/license review
for any separately distributed upstream core, production package identity,
signing/update trust, real upgrade/rollback and explicit public release
admission remain separate. The ordinary app remains a local development
preview and does not establish external connections.

Official Cargo references:
- https://doc.rust-lang.org/cargo/commands/cargo-vendor.html
- https://doc.rust-lang.org/cargo/commands/cargo-metadata.html
