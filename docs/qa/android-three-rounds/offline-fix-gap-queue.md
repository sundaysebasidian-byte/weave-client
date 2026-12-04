# Offline historical fixes · verification queue

[The queue](offline-fix-gap-queue.tsv) splits all 28 explicitly labelled Android release-fix bullets available at the 0.4.9 cutoff into 53 separately verifiable user-visible behaviors. This is not a total bug count. Older narrative entries and fixes bundled into source commits still need separate review against [the history inventory](android-history.tsv) and [unlabelled release narratives](android-release-narratives.tsv). The generator check proved every labelled source bullet appears in the queue; it did not certify historical coverage.

| Evidence status | Cases | Meaning |
|---|---:|---|
| property | 13 | A generated offline invariant passed for the named part. May not cover actual device integration. |
| device-tested | 3 | A previous recorded dedicated fixture directly exercised the named UI behavior. |
| partial | 9 | Some shorter sub-path is verified; the remaining acceptance column says what evidence is missing. |
| device-existing | 4 | An existing device fixture matched the behavior, but was not rerun in the current sweep. |
| device-needed | 6 | Needs real Android gestures, provider/permission state, screenshots, font scaling or visibility checks. |
| outside-network / outside-updater | 18 | Explicitly not advanced by the offline sweep. |

Two new bounded properties were verified without a server or device:

- **0.4.1 backup size boundary.** The production BackupFileReader was exercised across 120 generated combinations of limits, input lengths and fragmentation. A backup within the limit is returned byte-for-byte. An oversized backup reports the existing error and consumes only the first byte past the limit; occasional zero-length bulk responses cannot bypass the bound or hang the reader. This is not a decoder or end-to-end restore claim.
- **0.4.1 local history retry.** The production LinkHistoryArchive was exercised in 60 combinations of archive sizes, repeated read failures and archive-instance recreation. The already-saved archive and consent are not changed, no erase or write occurs, and a successful retry recovers the exact original bytes. The fixture has no live observations; UI detection and recovery visuals are separate.

The safest next device checks are (1) import and replacement when the system file picker is unavailable, using the already-isolated provider fixture, (2) the same panel on a narrow screen with enlarged fonts, and (3) scrolling after a retained Compose host has replaced its callback. Do not infer these from unit test counts or reuse a personal emulator.

No further speed change was made this round. The second system locale read after installing a ViewModel is required for retained instances after Android re-creates their Activity; the current measurement cannot justify removing it for all callers. Settings already uses LazyColumn and no independent trace attributed scroll delay to an avoidable local operation. The previously benchmarked single-locked locale snapshot remains the only candidate startup change in this phase.

The unchanged production sources and the two added offline properties passed the [entire JVM suite](offline-gap-unit-suites.tsv): 1,174 tests in 253 suites, zero failures, errors or skips. No emulator was started, and no APK or release was published by this round.

A subsequent offline pass added generated coverage for four distinct partial rows: provider-signalled local cancellation, truly truncated backup decoding, current-token import payload retention, and blocked grouped-route configuration. The platform/provider Job boundary, actual restore, durable import and actual routing behavior are not credited. The scoped proof numerator remains 15 of 53 for this pass (12 properties and 3 device checks); these four rows gained evidence without being counted twice.

After that audit, the local document Job-cancellation gap was reproduced and repaired between finite chunks. The scoped proof numerator is now **16 of 53** (13 properties and 3 recorded device checks); 37 cases still need evidence or are explicitly out of scope. [The change and exact before/after evidence](local-subscription-cancellation.md) do not certify device picker cancellation or blocking-provider interruption.

The next bounded sweep added four properties for save receipts, stale UI ownership, exact batch selection and the stored display label. It also corrected one earlier scope error: a cancellation callback tested in the backup reader is not wired into the application's backup-URI caller. The manual-label case earned scoped credit; actual backup cancellation moved to partial. The current numerator therefore remains **16 of 53**. See [what changed](offline-import-retention.md) and [exact remaining fixture groups](offline-batch-remaining.tsv).

The actual backup-URI read entry now checks cancellation before open, while reading and assembling bytes, and before handing the document to the decoder. That restores scoped credit for 0.4.5 fix 3a: **17 of 53**, with 36 rows in the [remaining grouping](offline-batch-remaining.tsv). This is JVM evidence for the application's document adapter, not a device/provider guarantee. See [the local backup receipt](local-backup-document-cancellation.md) and the [dedicated-device acceptance manifest](next-device-acceptance.md).
