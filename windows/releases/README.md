# Windows stable updates

The original Windows RC installer has no embedded update key. Install the first enrolled build manually from the official repository. This is the only bootstrap step. Do not import a new trusted root. A self-issued Authenticode publisher may still trigger SmartScreen; the app's update trust is separate.

The installed x64 app can check after startup and every 12 hours while visible, or on demand in Settings. When a check was due while minimized or in the tray, restoring the window can perform it without repeating a recent check. Settings also lets users turn background checks off; this is saved per Windows user and does not block a manual check. An update requires confirmation. The download shows progress and can be canceled before handing off to Windows Setup. Only a newer three-part version, signed for the Windows x64 stable channel, can start the official interactive installer. Existing permission, data migration, service and rollback checks still apply. Windows elevation remains explicit. After the installer successfully commits and the user finishes the wizard, it restarts the new version under the original, non-elevated user. If that identity is unavailable, the installer asks them to reopen Weave from Start. Manual installation retains the optional Launch checkbox; silent or failed installation does not restart.

## Keys and feeds

| Builds | Feed they read | Signed by |
|---|---|---|
| 0.5.1 to 0.5.15 | `windows/releases/stable.txt` on `main` | The first key, nonexportable on one PC (`Assets/windows-update-key.der`) |
| 0.5.16 and later | `stable-v2.txt` on the `windows-feed` branch | The cloud key (`Assets/windows-update-key-v2.der`) |

`stable.txt` is published one last time for 0.5.16 and then stays as it is: a build of any older version updates to 0.5.16 from it and gets later versions from the new feed. Do not change or delete it. The cloud key is a secret of the `windows-release` environment (`main` only); its owner keeps an encrypted backup outside the repository.

## Release procedure

1. In one pull request, bump the app and installer versions (including the Inno version resources and the asset name), write `windows/release-notes/X.Y.Z.md` and put `X.Y.Z` in `windows/RELEASE`. Move the released installer pinned by `windows-preview.yml` and `Test-UpgradeFromRelease.ps1` to the previous version.
2. Merge it. "Windows preview" builds and tests the installer on `main`; when it succeeds for a push by the repository owner, "Windows release" signs that same installer, checks the signed feed with `Weave.UpdateProbe --verify`, publishes `windows-vX.Y.Z` (never Latest), reads the asset back and only then writes `stable-v2.txt` to `windows-feed`.
3. Add the changelog row and regenerate the download page. Do not move a tag or replace the assets of a published release.
4. On Windows, verify a previous enrolled build detects, downloads and opens the installer, then verify the installed build, data, service lifecycle and cancellation. A rehearsal using a test-only signer/feed is not a production end-to-end update.

0.5.16 was the exception: signed on the PC that holds the first key, with `New-WindowsUpdateFeed.ps1` run twice on the same Authenticode-signed installer, once for `stable.txt` (`-PublicKey` the first key) and once for `stable-v2.txt` (`-Thumbprint` the cloud key, `-InstallerThumbprint` the first).

The feed is under 4 KiB: strict ASCII/LF lines for protocol, channel, platform, version, byte length, lowercase SHA-256, Base64 RSA PKCS#1/SHA-256 signature. The signature covers the first six lines including their trailing LF. Package URLs are derived locally. The HTTPS downloader allows only the fixed URL for feed redirects and GitHub’s exact release CDN hosts for package redirects, with no more than three hops. Downloads are capped at 512 MiB and stored without overwrite in a new pinned directory. No Windows reparse point is accepted in the staging path. After download the app reopens the file read-only, hashes its actual bytes, and keeps its deny-write/delete handle until the OS accepts the launch. No silent install, executable arguments, custom feed URL or downgrade control comes from the network. A lost or compromised key needs a new manually verified installer unless a build signed with it can still move users to another feed, as 0.5.16 did.

For the separate browser, network, and signed-upgrade acceptance gates, see the [Windows release network checklist](../../docs/qa/windows-release-network-gates.md).
