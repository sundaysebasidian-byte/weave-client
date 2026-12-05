# Home readiness acceptance probe · 2026-12-04 UTC

The probe is compiled **only into Android instrumentation**. It uses the existing debug acceptance application ID and the installed application's real MainActivity, profile loader, AppViewModel and Compose screens. No shipping telemetry, feature switch, dependency, new permission, network request or user-profile access was added.

| Stage | Evidence |
|---|---|
| Profile loading | A short hold of the existing profile lock in an isolated, empty test profile makes the real loading view visible. Home/dock must not exist while the lock is held. |
| Profile recovery | The existing disposable recovery test must show the retry control but no loading screen or Home nodes. Moving the test-owned fixture aside and pressing the normal retry button restores Home. |
| Home loading | A partially exposed Home cannot be accepted just because its tabs or app chrome have appeared; the real view model must finish reading local subscriptions and no modal can be blocking the screen. |
| Home ready | The production Home hero and Home tab are visible, the selector exposes a click action, the real local load succeeded, and no modal remains. This is the first *observed semantics-ready* state, not a hardware draw-complete timestamp or a real-user timing. |

On the disposable offline Android 36 AVD, both new HomeReadinessProbeTest cases and the recovery/retry case passed. Smoke sample: 1,413 ms from ActivityScenario dispatch to observed Home in one already-running test process; initial welcome dismissal occurs outside the measured interval. This number includes instrumentation overhead and has no A/B performance meaning. The previous optimized APK launch times report the first Android Activity draw; they cannot be compared to 1,413 ms or used as Home-ready timings.

Test APK SHA-256: `a61b9e3b554f6d873a186f3b105c2df48fd42d83c03c6bb50a583fc0a774a78e`. Acceptance app APK SHA-256: `79d355d1492e924f4cc77c13b2ef2eca1ee9b8ced667b51f753b293a68c7f969`. Neither is a production APK. See [instrumentation result rows](home-ready-device-tests.tsv).

## Reproduce

Build `:app:assembleDebug` and `:app:assembleDebugAndroidTest` with `-PweaveDeviceTest=true -PweaveArm64Only=true`. Use only the dedicated acceptance application on a named disposable offline emulator, never a normal user's profile. Pass `-e weaveIsolatedEmulator 1` to the standard AndroidJUnitRunner for the two classes in the receipt (run only the named recovery method). The probe can dismiss a fresh profile's welcome guide using the normal UI outside the timing. It refuses a production package name, non-emulator, an active default route, or airplane mode off.

The first attempted setup used an external accessibility dump to dismiss the guide; that dump produced no XML on a newly booted fixture. Replaced that preparation with the Compose test using the production guide button instead of weakening the readiness assertion. This probe does not install itself or reset user data. A future performance claim needs paired measurements on equivalent release configurations with separately identified first frame, Home semantics-ready and actual hardware presentation. No release/sign action was performed.

See the [unadopted group-label CPU trial](label-projection-probe/README.md) and the added historical raw-label ownership property: arrival order, lookalike/Unicode labels and later duplicates cannot assign another record's measurement.

The latest [full Android JVM run](fixture-close-race/full-suites.tsv) passed all 1,172 tests, including the new property test. A recurring [test-double race](fixture-close-race/README.md) was reproduced and fixed only in the test; production remained unchanged.
