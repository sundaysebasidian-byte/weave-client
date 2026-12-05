# Selected backup cancellation: production caller now honors the reader checkpoints

Base: `bcfe1566524b272d15a85832a43115b8ebe72280`. Scope: the bytes of a single locally selected backup document, before the decoder. No emulator, phone, live connection, production key, published artifact, or timer change.

The previous caller used the two-argument reader with a no-op cancellation callback. To verify the product gap, the existing open/use/read operation was placed behind the new document adapter without altering it, then the adapter's owner was cancelled during the first ordinary 1 KiB chunk of a 4,097-byte synthetic document. The original behavior read **six times instead of one**, despite the cancellation. Its failed result is retained as `.perf-local/backup-document-cancel-before.xml` in the isolated checkout.

`AppViewModel.readBackup` now uses that same adapter with the current coroutine's cancellation check, reusing the Java reader's checks between provider calls and at assembly checkpoints. Cancellation is also observed before opening the local document and once the existing close completes, before bytes can reach the decoder. The existing stream ownership, error text, 64 MiB cap, byte content and backup format are unchanged. No write path, decryption, permission, system behavior, UI text or layout changed. This does **not** interrupt a read already blocked in the Android provider, add a new Cancel control, or promise cancellation of decryption after the reader hands over completed bytes.

New properties exercise three input sizes and three controlled points (first read, zero-length read fallback, EOF immediately before assembly), cancellation before provider open and during close, byte-for-byte parity for 21 successfully completed fragmented documents, and unchanged missing-document and provider I/O failures. The existing reader-property suite also exercises each assembly checkpoint and first overflow byte.

The historical evidence count is now **17 of 53** (14 offline properties, 3 prior Android fixture results). This covers the actual adapter that the app calls, not an end-to-end picker gesture or provider integration result. The [next-device manifest](next-device-acceptance.md) names that remaining acceptance.

The serial [Android JVM run](backup-document-unit-suites.tsv) completed **1,187 tests in 254 suites**, with zero failures, errors or skips. The baseline test XML SHA-256 is `755ad3481e67c429c8348df0e11224692c94bac410b2283b19577f1ac403efb1`; the three post-fix document methods are separately identifiable in the suite receipt.
