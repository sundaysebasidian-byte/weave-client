# Android regression sweep · 0.4.9 baseline

Source revision: `866600c140177f21c607acde8b311ea8d5c19812` (main), Android versionCode 131. These are engineering measurements, not release notes. Tests use offline, synthetic data. They are not a security, device-compatibility or network-throughput certification.

## Performance

On an M4 Mac/JVM, 5 cold-process pairs alternating original/candidate, the same generated 512 names per batch:

| Measurement | Original | Candidate |
|---|---:|---:|
| Median first 512 labels, including class initialization | 32.115 ms | 23.608 ms |
| Warm median of median time/name | 3,213 ns | 215 ns |
| Median of p95 batch means, per name | 5,572 ns | 315 ns |

31 measured batches per process, after 12 warm-up batches; each measured batch loops 12 times over all 512 names. [Raw pairs](monogram-pairs.txt) columns: build, first batch (µs), median (ns/name), p95 batch mean (ns/name), checksum. All ten checksums match. A separate fixed-seed comparison across the original and candidate class loaders matched on 40,000 names, including Unicode, word boundaries and precedence. The changed function is used only when the Home exit title changes; this is **not** a 15× or 100× Home/app speedup.

[Actual optimized Android APK measurements and raw samples](device-report.md): no whole-app speedup; see cold/warm launch, repeated Settings scroll and same-APK controls.

## Maintained code

Same 351 files before/after: tracked Kotlin and Java under app/src/main/java, handwritten C/C++ under app/src/main/cpp, plus native/qr-luma/kernel.rs and native/subscription-envelope/src/lib.rs. Excludes generated outputs, assets, bundled binaries, build scripts, tests, XML, comments outside those files, docs and other platforms. Physical lines 60,364 → 59,053 (−1,311; −2.17%); nonblank 57,068 → 55,755 (−1,313). No minification, moving functions to tests, or deleting translations. Of the reductions, 1,309 lines were unused named imports spread over 16 UI files. Two genuinely distinct locale fallback policies remain separate: one returns null for unknown languages; the other uses English. Four lookups now share the appropriate implementation. This is not a 50% reduction in logic.

## Verification

On 2026-12-04 UTC, the entire offline Android JVM unit task `:app:testDebugUnitTest` passed: 1,169 tests, 253 suites, zero failures, errors or skips. [Suite receipt](unit-suites.tsv) is derived directly from JUnit XML. The additions include 27 generated or exhaustive property tests; existing example-based tests are not counted as properties. The Android emulator back-navigation check and APK user-path benchmarks were run separately. Full instrumentation, phone frame rates and exhaustive real-world parity remain unverified.

[Follow-up checkpoint](followup-checkpoint.md): more explicit startup stage timing, 4 device-tested Chain flows, and the additional property checks.

[Home readiness probe](home-ready-probe.md): dedicated Android validation of the real loading, ready and recovery screens, plus a measured CPU experiment that did not meet the bar for shipping.

[Measured Android locale startup optimization](startup-locale-cold-path.md): one fewer settings XML read on the already-migrated startup path, with paired real Android cold-process data and matching behavior.

[Per-fix offline gap queue](offline-fix-gap-queue.md): all 28 labelled fixes mapped to 53 concrete outcomes, distinguishing actual proof, partial evidence and missing acceptance.

## Regression inventory

- [203 Android history entries](android-history.tsv): 172 non-merge commits touching app/src/main or the two shipping Rust modules and 31 first-parent integrations; merges repeat changes and are not counted as additional bugs. Excludes pure test and docs commits from the implementation inventory, and does not recover bugs that were never committed or described.
- [26 Android release records](android-releases.tsv): includes early narrative-only releases, excludes the three Windows releases. [28 labeled fix bullets](android-release-fixes.tsv) appear in single-language or bilingual fix sections. A bullet can include multiple bugs. No labeled section is **not** evidence of no bugs. The [separate narrative queue](android-release-narratives.tsv) captures bullets of releases without a labeled fix section, including improvements and non-defects. Narrative prose, bundled work and implementation changes still need individual review before claiming exhaustive coverage.
- Rebuild these TSVs with `python3 tools/inventory-android-regressions.py 866600c /path/to/public-releases.json /tmp/weave-audit`. Use a complete GitHub Releases API array for this cutoff; pagination is the caller's responsibility.
- Generated tests are in `app/src/test/java/io/weave/client/ui/{OfflineUiPropertiesTest,PublishedRegressionPropertiesTest,UiOwnershipPropertiesTest,OfflineUserFlowPropertiesTest}.kt`. They use the shipping classes and a distinct expected result/observable invariant, not an imitation of production UI code.

### What is specifically protected

| Regression family / source commit | Machine-checked invariant |
|---|---|
| Local rule reads arriving after commits or newer results (4284f70) | Generate read, write, failed and out-of-order completion histories. Only a read begun after the last published point can replace it, never twice. |
| Identical import titles / stale dialogs (e50dbfa) | Exhaustive finite shown, tapped, completed, busy combinations. Only the matching unfinished owner confirms; a busy preview cannot share ownership. |
| Compact route badge and subscription name truncation (e50dbfa, 2a43696) | Generated Unicode scalar strings: the compact label contains precisely the first scalar; the 80-UTF-16-unit stored name is the longest valid prefix. |
| Home exit labels (60a95aa) | All 676 flag pairs override earlier/later keywords. Attached ASCII letters prevent a regional alias match but do not hide a later free-standing valid hit. |
| Wide connection endpoint (e50dbfa) | Random text/control/window widths choose the least intrusive layout; adding space never makes a line less readable. |
| Connection label chains, list representation and blanks (4284f70, e50dbfa) | Lists are not mutated or reordered; a semantic reference produces the identical label for linked and array lists, including Unicode spaces. |
| App picker and terminal notification partition (7534e51, 4284f70) | Stable launcher order and duplicate semantics survive stale/repeated routes; terminal names are partitioned in input order, no premature outcome reads while running. |
| Diagnostic rendering (f92fa3a, 59023f2) | Failed/missing input cannot create a chart reading. Relative data size cannot reverse the bars. Repeated closing does not revive partial results or invent a report. **Not** an HTTP deadline/OS integration test. |
| Canceled gestures, entrance replay (939cbde, 2a43696) | Direction mirrors in RTL; vertical motion cannot advance a tab. Visiting multiple screens and filtering cannot replay the same slot. The baseline already exhaustively checks overlapping polling suspension in DashboardScrollGateTest. Generated, shuffled navigation callbacks now independently verify that a retired drag cannot unlock either a later drag or still-active tab transitions. |
| Stale snackbar and system consent UI (2166cd0, 4284f70, e50dbfa) | Dismissing an earlier notice preserves a different current one and its error; a retired permission attempt remains retired across recreation and cannot revive on a late grant. |
| Backup picker ownership / stale on-demand reads (af1cac0, 4284f70) | Wrong, canceled, repeated and restored callbacks cannot consume the current action; view ownership invalidation suppresses stale results. No backup encryption changes. |
| Log collection and expiry countdown (163901a, 29e84c4) | No buffered append after release, no lost/reordered retained rows; generated expiry offsets terminate exactly and never sleep past the deadline. |
| Large backup cancellation and reads (e8dfa36, ebbc51a) | BackupReadPropertiesTest walks every cancellation checkpoint across ten boundary sizes including final assembly, and checks 180 generated stream fragmentations without reading real backups. |
| Restored/dismissed onboarding, notification guidance and stale palette previews (82b0db1, af1cac0, b8cbe0d) | All guide/action pairs reject late callbacks without reading their inputs; all 64 notification conditions choose a legitimate available action. Across all 512 palette triples an edited selection is never overwritten. |
| Locale lookup refactor (this candidate) | All supported language families keep the same region/case handling; traditional Chinese and unknown input/tag retain each table's original distinct fallback. |

### Public release claims still requiring separate evidence

The raw TSVs index the source; they do **not** mark an unreviewed bug as property-tested. Examples and coverage decisions for every explicitly labeled release:

| Release | Fix rows | Coverage boundary |
|---|---|---|
| 0.4.9 | 1–3 | Canceled report *presentation* has a generated invariant. System Always-on, quick service stop/start, deadline expiry, 204 and malformed transport data require independent lifecycle/transport evidence. |
| 0.4.8 | 1–2 | Network handover and grant revocation: not inferred from offline UI tests. |
| 0.4.7 | 1 | SensitiveClipboardAccessTest exists as Android instrumentation. New tests do not simulate the OS clipboard or certify actual paste results. |
| 0.4.6 | 1–4 | Scheduler overlap has an existing exhaustive test; entrance-slot replay and name truncation now generated. Existing WeaveEntranceDeviceTest targets preload animation; it was not run in this sweep. Row 4 now has generated local-storage failure / re-consent histories: opting in cannot adopt orphan data; reading malformed consent marker bytes through Android storage itself remains unverified. |
| 0.4.5 | 1–3 | Every cancellation checkpoint across 10 synthetic input sizes now aborts before completion; multiple short reads preserve every byte. Manual import round-trip and rule recognition remain separate. |
| 0.4.3 | 1–4 | Snackbar ownership covered; replacement-prompt placement, font/scroll, provider import compatibility, expired sessions and renewal alerts not closed by this sweep. |
| 0.4.1 | 1–4 | Old buffered log appends and import-preview ownership covered as state transitions, not full UI journeys. Draft persistence, stale recommendation, update notifications, timeout distinctions, canceled file reads/invalid archives, and retryable history remain distinct. |
| 0.4.0 | 1 | Stale local palette writes are checked for every before / target / current selection. Missing group binding still needs its own property. |
| 0.4.0 RC6 | 1–6 | On the offline Android 36 device the standalone tab-back property verified Routing, Subscriptions and Settings each return to Home for both APKs. Direction/threshold and other ownership properties do not prove on-device double taps, tinted geometry, aligned titles, callback freshness or live drag visuals. |

Do not claim that all historical Android bugs are property-tested. In particular, OS integration, wide-font layouts and screenshot regressions need their own checks in addition to property tests. Physical networks and real user data were not exercised.
