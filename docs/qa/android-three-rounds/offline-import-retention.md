# Bounded offline batch: keep committed imports and preserve exact labels

Base: `be2368cbfd263c295ac5f4b5d03000b5c7b5b4f6`. No device, emulator, network probes, account, real document data, or public action.

## A committed import incorrectly looked as if nothing was saved

On the previous revision, an isolated test wrote a selected local record to a temporary file on the same dispatcher used by the product repository. Cancelling during handoff back to the UI left that record in the file, while the UI's owned state had neither a completed import nor a refresh warning. It could make users retry a write that was already committed. The first red JUnit result is retained as `.perf-local/reviewed-import-commit-before.xml` in this worktree; one simple outer dispatcher wrapper was also tested and rejected, because cancellation inside the nested repository scope can still suppress the returned value.

The fix reports the committed, immutable subscription receipt in the repository's existing IO block, after `store.save` / `store.saveNewBatch` succeeds and before Kotlin can discard that block's return to Main. The receipt itself is kept by the current UI coroutine; it does not update UI on IO. Cancellation is still propagated. The cancelled path never refreshes nodes, mutates the active list or requests a runtime reload, and it cannot write over a newer owner even if the visible title is identical. No changes to validation, transport, credentials, provider access, update, permissions, storage writes, or layout.

The regression runs single and batch saves with 1, 2 and 20 records and both before-write and after-write cancellation. It checks the bytes of the synthetic file, exact returned IDs, explicit saved-but-refresh-needed state after the commit and no completed state without a commit. A second generated test allows a completed old save to return or be cancelled after a newer same-title preview becomes current, for both single and batch import. This is not evidence that every Android lifecycle interruption is recoverable, nor does it claim that an uncertain platform write was committed.

## Additional properties and remaining scope

- **0.4.5 fix 1a**: 48 generated manual labels passed normalize, editor reopen, stored-index representation round trip and the exact display projection. Cases include 64 UTF-16 units, supplementary Han, emoji, multi-codepoint emoji and YAML-sensitive text. No actual editor/ContentProvider/Android disk state changed.
- **0.4.3 fix 3g**: 32 seeded local multi-file cases passed selection by document ID, retaining the correct normalized payload and counts even when every file title matched. Confirmation cannot replay. The dispatcher/ownership tests cover losing the completed receipt or replacing a new preview, not Android persistence across an actual database/activity restart.
- **0.4.5 fix 3a**: prior test proved reader-library checkpoints, but the Android backup URI caller uses the no-op overload; it is not a direct backup cancellation proof and was downgraded to partial. The library had another ordinary selected-file caller that actually supplies cancellation. This batch did not alter the backup flow.
- The [explicit-fix queue](offline-fix-gap-queue.tsv) remains at **16 scoped proofs / 53**: newly verified manual-name projection replaces the overcounted backup cancellation case. The queue still distinguishes property from device proof and is not a count of every historic bug. [Remaining groups](offline-batch-remaining.tsv) map all 37 non-verified rows once to precise fixture prerequisites. Pure parser compatibility, controlled network/runtime, permissions, and updates are not inferred from this offline package. Some rows can be addressed in a dedicated Android test or independently scoped parser run, but no test double is treated as a real Android result.

This checkpoint included no performance conversion, no validated speedup, no release or change to the 02:00 Beijing job.

The serial [full offline JVM run](offline-batch-unit-suites.tsv) completed **1,184 tests in 253 suites** with zero failures, errors or skips. The failed pre-fix single-test XML SHA-256 is `a7b4809f199f1f01c693dcf286203bb2a50efd9831d54850e5f8a37a3e335c58`.
