# Optional installed core custody — private CI only

The ordinary Linux development preview may inspect one fixed installed package
path, `/usr/libexec/weave-linux-prototype/core/mihomo`, only when the person
chooses **检查本机核心** in Diagnostics. The default app still works without
that component. It does not execute it, accept arbitrary paths or config,
inspect credentials, change networking or install anything itself.

The verifier uses the existing upstream v1.19.35 binary identity shared with
the isolated fixture. It checks real root-owned, non-writable ancestor
directories, a root-owned regular executable with exact 0755 mode and a single
link, no-follow/nonblocking open, the actual opened metadata, ELF64
architecture, bounded exact byte count and SHA-256, and unchanged metadata
after the read. Only a typed local status is shown or copied; no path or raw
file content is included in the diagnostic report. A positive result describes
the most recent file check, not a running connection or permanent trust.

The **separate** development-only companion package contains only the fixed
upstream core, a public identity receipt, and the actual upstream GPLv3
license. Native standard x64/ARM64 CI fetches the exact locked official
compressed archive, verifies both archive and extracted hashes, verifies the
pinned upstream LICENSE git blob, and constructs two distinct ephemeral
Debian package revisions of the **same** locked core. The isolated network-none
dpkg test validates absent, installed, same-core package upgrade, owner/mode/
hardlink/symlink rejection, architecture/digest corruption rejection, recovery,
and uninstall with the ordinary application still usable. The default app
checks as an unprivileged user, never starts the core.

This is not a production package or a public distribution. No companion binary
is uploaded or publicly published by this workflow. For any later distribution
the exact upstream corresponding source, build instructions, dependencies,
notices and applicable release/licensing requirements must be independently
completed and reviewed alongside the binary; a source URL alone is not claimed
as complete distribution compliance. Exact upstream source:
https://github.com/MetaCubeX/mihomo/tree/af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0 .
Actual connection capability still requires reviewed config/secret custody,
ordinary privilege and network integration, and production signing/release
gates. No production credentials, trust changes, endpoints or live VPS service
operations are part of this acceptance.
