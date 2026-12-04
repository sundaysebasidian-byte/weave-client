# Android test-double close-count race

An unchanged JVM test used a CountDownLatch to release a fake response read. Its old close method checked the latch count, called countDown, then incremented a separate statistic. Two legitimate cleanup callers can both observe the original latch count and count the same fake response twice. Before the fixture change, the full suite recorded expected 9 / observed 10 twice. A restart could make the original failure disappear; neither the failed XML nor the test timing was ignored.

Production preserves two cleanup routes: request-owned finally and best-effort deadline abort. They are expected to be able to race. The production DiagnosticHttp.kt and CommonEndpointProbe.kt Git blob IDs are unchanged from the baseline: 8249291f5f65e41de53d06dc4f7f9d652f0f033b and 92f5f5b2e5c522915110946aef6d5d958931549a.

`java FixtureCloseRace.java` is a network-free model of the test-double interleaving. It deliberately pauses both old checks before either can release the latch. The same rendezvous with a per-instance atomic registration records one release. [Controlled output](proof.txt) contains 100 matched runs. It demonstrates the fixture count race; it does not model TCP, DNS or production cleanup latency.

Only CommonEndpointProbeTest's fake changes. The existing 70 ms request deadline remains. The original 2 s outer budget now includes observing asynchronous fake close completion. The fixture still requires exactly as many closes as result rows and requires every result to report TIMEOUT and no HTTP status; a missing close cannot succeed. Production behavior, endpoints, timeout values and security behavior do not change.

After the fixture repair, four consecutive isolated runs executed 16 tests each with zero failures ([focused receipts](focused-suites.tsv)). The full suite passed immediately afterwards: 1,172 tests in 253 suites, zero failures/errors/skips ([full receipt](full-suites.tsv)). The original failing XML was retained in the isolation workspace, not overwritten by the new receipt.
