# Third-party code and references

Weave vendors source-built `libclash.so` binaries for four Android ABIs and a `darwin/arm64` Mihomo
executable for macOS. The corresponding source
coordinates, toolchains, tags and artifact hashes are recorded in `core-lock.properties`; reproduction
instructions are in `docs/CORE_PROVENANCE.md`.

Design and architecture references:

| Project | Role | License / note |
|---|---|---|
| [Clash Meta for Android](https://github.com/MetaCubeX/ClashMetaForAndroid) | Android compatibility and Mihomo integration reference; candidate source pinned at `7d82b6ca8f35d16db7b19dcf5d6aded4e5f89088` | GPL-3.0 |
| [Karing](https://github.com/KaringX/karing) | Multi-subscription and rule-management product reference | GPL-3.0-or-later plus naming restriction in its license file |
| [Mihomo](https://github.com/MetaCubeX/mihomo) | Vendored native core built from submodule `af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0` | GPL-3.0; RC4 notices preserve the RC107 ARM64 linked-module SBOM and license collection |
| [MetaCubeX meta-rules-dat](https://github.com/MetaCubeX/meta-rules-dat) | Immutable lite GeoIP/GeoSite data bundled for optional China-direct routing; exact assets and hashes are in `geodata-lock.properties`. Domain and network lists for service routing, see `docs/GEODATA_PROVENANCE.md` | GPL-3.0 repository, generated data; retain upstream source attribution and audit each pinned release |
| [v2fly domain-list-community](https://github.com/v2fly/domain-list-community) | Domain lists for the macOS app's built-in policies, see `docs/GEODATA_PROVENANCE.md` | MIT |
| [sing-box](https://github.com/SagerNet/sing-box) | Candidate second engine and Android package-name routing reference | Verify exact pinned revision before integration |
| [AndroidX](https://github.com/androidx/androidx) | Android UI and lifecycle libraries | Apache-2.0 |
| [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) | Version 1.5.3; lifecycle-bound live QR preview and bounded image analysis, decoded locally with ZXing | Apache-2.0 |
| [ZXing](https://github.com/zxing/zxing) | QR generation and payload utilities | Apache-2.0 |
| [SnakeYAML](https://github.com/snakeyaml/snakeyaml) | Version 2.5, bounded data-only Clash YAML parsing with SafeConstructor | Apache-2.0 |
| [Yams](https://github.com/jpsim/Yams) / [LibYAML](https://github.com/yaml/libyaml) | macOS YAML parsing; Yams 6.2.2 pinned in `macos/Package.resolved`, with streaming resource checks before composition | MIT; notices in `macos/Resources/Licenses/`, included in macOS packages |
| [curl / libcurl](https://curl.se/libcurl/) | macOS system HTTPS library, dynamically linked; the socket callback enforces the subscription destination policy before connection | curl license; supplied by macOS, no libcurl binary is bundled |
| [Android apksig](https://android.googlesource.com/platform/tools/apksig/) | Version 9.2.0, independently authenticates Weave Next APK signatures before export | Apache-2.0 |
| [OkHttp](https://github.com/lysine-dev/okhttp) / [Okio](https://github.com/lysine-dev/okio) | Android HTTPS transport with validated DNS addresses; OkHttp 5.5.1 / Okio 3.18.1 locked in `app/gradle.lockfile` | Apache-2.0; included upstream licenses remain applicable to Android redistribution |
| [Shizuku API](https://github.com/RikkaApps/Shizuku-API) | Version 13.1.5 (`api`, `provider`, `aidl`, `shared`); starts the hotspot helper with the shell permissions the user grants in Shizuku. The Shizuku app itself is not bundled | MIT; notice in `app/src/main/assets/licenses/` |

The [RC4 public prerelease](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.4.0-rc4)
provides `Weave-RC110-Corresponding-source.zip`: its exact Weave tree, pinned
CMFA/Mihomo sources, 119 Go module source archives, patches and build instructions.
GitHub's automatically generated source ZIP is not a substitute for this complete bundle.
Weave source, its CMFA patch, lockfiles and build instructions are available under the matching tag.
Source-availability obligations also apply to preview binaries, not just production releases.

`Weave-0.4.0-rc4-build110-Notices.zip` preserves the original RC107 runtime Maven
and ARM64 Go inventories, dependency copyright, licenses and NOTICE files. RC107
to RC110 dependency, core and geodata locks are unchanged; the inventories were
not regenerated. Preserve this exact bundle and corresponding source with redistributed
binaries. Coverage is Android ARM64, not all platforms or proof every class survives R8;
this is not legal or security certification.

`main` now integrates the RC4 code and tests while preserving its existing fixes
and reviewed documentation. The published binary's fixed corresponding Weave source
remains the immutable `v0.4.0-rc4` tag at
`908fbc16465a0495c5b28ece9b38b39e7ff0e3e8`.

Android policy-pack verification uses [Bouncy Castle Java 1.87](https://www.bouncycastle.org/download/bouncy-castle-java/)
via `org.bouncycastle:bcprov-jdk18on:1.87`. Its [MIT-based license](https://www.bouncycastle.org/about/license/)
is retained in the upstream artifact. Only the lightweight Ed25519 verifier is called; no provider is installed.
