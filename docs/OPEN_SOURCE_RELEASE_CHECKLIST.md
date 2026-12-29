# Open-source release checklist

An unchecked item is a release blocker unless the release is explicitly marked as
an unsigned developer preview.

## Source and licensing

- [ ] Tag exactly the commit used for every binary.
- [ ] Generate SPDX or CycloneDX SBOM for Android, Go core, iOS, and macOS.
- [ ] Generate the complete copyright and third-party license bundle.
- [ ] Publish corresponding core source/patches/build instructions next to binaries.
- [ ] Verify `core-lock.properties` and `geodata-lock.properties` hashes.
- [ ] Run a clean-history secret scan.

## Local-open-source boundary

- [ ] Confirm the exact build has no Weave account/backend, proxy relay, node marketplace, telemetry, crash reporter, silent app-install path, dynamic remote configuration, bundled node credentials, or hidden management endpoint.
- [ ] Run `bash tools/audit-local-release.sh` and review [`NETWORK_ENDPOINT_INVENTORY.md`](NETWORK_ENDPOINT_INVENTORY.md) against the actual code and binary.
- [ ] Ensure README, privacy notice, screenshots, issue templates, and release notes do not promise anonymity, zero logs, guaranteed availability, regulatory exemption, or bypassing network controls.
- [ ] State clearly that user-selected subscriptions, nodes, DNS resolvers, IP-quality services, and destinations are third parties and that Weave is not a hosted access service.
- [ ] If distributing or operating in a jurisdiction with additional network, data, telecom, or content rules, obtain a fact-specific legal review before release; open source, free use, and no profit are not automatic exemptions.

## Build integrity

- [ ] CI unit tests, lint, release/R8 build, iOS unsigned build, and macOS tests pass.
- [ ] Build from a clean checkout using documented toolchains.
- [ ] Sign Android AAB/APK with the production lineage.
- [ ] Sign and notarize macOS artifacts with the intended entitlement profile.
- [ ] Sign iOS App/Extension with matching App Group and Packet Tunnel provisioning profiles.
- [ ] Verify every iOS XCFramework slice hash, SBOM, corresponding source, and Network Extension memory budget.
- [ ] Publish SHA-256, native symbols, R8 mapping, SBOM, and provenance attestation.
- [ ] Make the GitHub release immutable after all assets are attached.
- [ ] For the Android Weave Next channel use `weave-next-v<version>` consistently for tags and `Weave-Next-<version>-build<versionCode>-arm64-v8a.apk` for the sole matching ARM64 asset. When publishing dual ABI, also provide exactly one `Weave-Next-<version>-build<versionCode>-x86_64.apk` from the same locked release build, never a universal or differently signed APK. Ensure public metadata includes its size and SHA-256 digest, and mark release candidates as prereleases. Match the documented Weave Next package and production signer. Never replace a legacy asset or mark a prerelease as stable.
- [ ] Run `tools/verify-android-artifact.py` from the checkout used to build the APK. Pass `--application-id io.weave.client.next` for Weave Next and the confirmed public signing certificate fingerprint for stable builds. The default remains ARM64. Audit x86_64 explicitly with `--abi x86_64`; the audit verifies the selected library against `core-lock.properties`, reproduces the packaged hash using the locked Android NDK, and checks the native ELF ABI and required bridge/core.
- [ ] Query the published release using `gh api repos/sundaysebasidian-byte/weave-client/releases/tags/<tag>`. Pass the saved response to `--release-json` when auditing the final APK. The audit matches the release channel and APK digest and checks that the source and notice archives are listed with digests. Verify the archive contents and tag commit separately. For dual ABI, provide both architecture-specific Corresponding-Source and Notices ZIP pairs, compare six exact public assets with independently retained local material via `--dual-material-dir` and run full artifact audit once per ABI. The ARM64 download remains the explicit primary regardless of upload order; provide a distinct x86_64 download link.
- [ ] On a disposable Android ARM64 target, verify the published feed, opt-out and manual check separately from a signed in-place upgrade. Exercise rejection of wrong package, signer, build and modified bytes. For a successful upgrade, cold-start and compare local profile data before and after. Do not count a synthetic feed or debug APK as publication or production-signature evidence. Independently exercise the full x86_64 debug roster on an actual x86_64 emulator and clean signed x86_64 launch/core/VPN/reopen; the first x86_64 release has no historical signed x86 predecessor, so do not claim signed overlay upgrade until a real prior x86 release can be installed and upgraded. Verify correct installed-ABI feed selection, persistent metadata rejection and matching signer; keep the ARM64 gate unchanged.

## Runtime validation

- [ ] IPv4, IPv6, dual-stack, DNS and WebRTC leak tests pass.
- [ ] Wi-Fi/mobile switching, Doze, lock screen, always-on, and kill switch pass.
- [ ] Per-app fixed/automatic/direct/block routes match the actual observed exit.
- [ ] 100 connect/reload/disconnect cycles leave no TUN, service, port, or plaintext.
- [ ] Test current Pixel, Samsung, Xiaomi/Redmi, OPPO/OnePlus, and vivo firmware.

## Policy and communication

- [ ] Privacy notice matches the exact build and all bundled SDK behavior.
- [ ] GitHub private vulnerability reporting is enabled and tested.
- [ ] Store VpnService declaration, Data Safety form, screenshots, and review video match.
- [ ] Record known limitations and migration or rollback behavior in the release review. Document any steps users need in the guide.
- [ ] Follow the [release notes template](RELEASING.md#发布说明模板) on GitHub and the website. Include only user-facing improvements and fixes. Quantify measured gains for the specific operation and match figures across languages.
