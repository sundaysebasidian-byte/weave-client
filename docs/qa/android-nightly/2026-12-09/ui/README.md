# Android interaction lane · 2026-12-09 Beijing

Base: `0345c0922121b39bedd281017be9e8e48c941b7b`. No change to VPN, endpoint, subscription, signing, UI copy, night-mode or refresh-rate caps. No production/device data.

## Executed on a desktop JVM (not on Android)

| ID | Before → after | Evidence |
|---|---|---|
| A01 | A CJK letter suppressed measurement of an adjacent Latin product name → measure the Latin run, permit ordinary CJK line breaks, including supplementary ideographs. | Baseline omitted “Disconnected”; candidate checks exact measured strings and 1,500 seeded mixed labels. |
| A02 | A nonbreaking space split a headline for sizing → keep a nonbreaking phrase, including its attached CJK neighbor, together. | Baseline emitted “8”, “MiB”; candidate measures “8 MiB”. |
| A03 | Tabs, carriage returns and explicit zero-width breaks were measured as one long word → no unnecessary shrink across those breaks. | Baseline measured `one\ttwo\r` as one run; tested new runs. |
| A04 | 1023 KB/s → 1.0 MB/s rolled down and the return rolled up → compare the original integer samples, independent of display units, language and rounding. | See before-unit-rollover.txt, candidate tests include missing samples and precision above 2^53. |
| A05 | Portrait dial bounds could put options outside tiny/short windows → shrink the popup and use scrollable choices whenever either dimension is insufficient. | Real placement helper checks 384 width/height/anchor/direction combinations plus regular placement. Compact radio interaction remains device-unverified. |
| A06 | Fixed chart gaps consumed all available width or produced negative-width segments → limit gap to leave visible data in constrained panes. | 6,000 width/count pairs plus normal-size checks. |
| A07 | Home bandwidth history did not mirror in RTL like the detail chart → same mirrored x-axis, control points and filled closure for both. | Path command tests include exact RTL mirror, existing 512 randomized LTR paths unchanged. No rendered RTL screenshot here. |
| A08 | Ripple recomputed four distances on every frame → evaluate the farthest corner once per origin and drawing size. | 20,000 four-corner comparisons bit-identical, including off-canvas centers. 230,400 synthetic geometry frames over 1,536 centers: 1.636 → 0.410 ms median (3.99×), **not app or renderer speed**. Harness: tools/perf/HomeWaveGeometryBench.kt. |

## Implemented and source-reviewed; Android runtime evidence still required

| ID | Before → after | Suggested acceptance |
|---|---|---|
| A09 | Fling/drag frame-rate voting missed raw dock scrubbing → emit an Android frame-rate hint only during a locked dock drag. No forced display mode, measured refresh rate or battery claim. | Drag, cancel, release, inspect frame-rate vote, and check idle on an appropriate device. |
| A10 | Repeated motion against a clamped edge dispatched identical pager deltas → dispatch the first and changed positions only; retain cancel/settle. | Drag past either edge and back, in LTR and RTL. |
| A11 | Interrupting a knot animation could strand the weave in a squeezed/flashing pose → reset pull and flash on loss of readiness. | Disconnect mid-pull, next weave should start from its normal shape. |
| A12 | A cancelled connection wave could remain half-drawn → only draw while its animation is running. | Connect, immediately disconnect, compare with resting frame. |
| A13 | Fast disconnection could leave the success halo frozen around the button → only show the halo when connected. | Disconnect during the success pulse. |
| A14 | Per-frame radial shaders during knot transition → scale a cached gradient, preserving radius and opacity curves. | Compare connected/transition frames on light/dark palettes. |
| A15 | Zero-size home surfaces could request zero-radius gradients or generate undefined geometry → skip the empty draw. | Collapse then expand host. |
| A16 | The dial could submit a second change while waiting to close. A drag could cancel the closing job and reopen the selection path → the first selection consumes this opening; only the delayed close resets it. | The hosted named list includes duplicate semantics actions and physical tap→drag in arc/LTR and large-text compact/RTL, plus a new opening where the opposite swipe must work. |
| A17 | Dial group used an untranslated description; large dial labels could be separate from the radio action → localized group and merged label/action, including compact layout. | New accessibility instrumentation plus TalkBack spot check. |
| A18 | Home measured eight narrow samples even on wide or clearly stacked layouts → shape the narrow style only when it can affect layout. | Existing full width/font-scale/locale matrix. |
| A19 | Detail chart sent each cubic to the native path twice → build the line once, copy to fill and close. | Existing sampled-coordinate tests pass; renderer parity needs Android. |
| A20 | Zero-duration motion still hid entrance rows during the stagger delay → display at full opacity immediately. | The hosted named list explicitly includes the first-visible-frame pixel check in HomeMotionScaleTest. |
| A21 | Rows retained their entrance graphics layer after settling → discard the entrance layer when finished without replaying it. | Existing WeaveEntranceDeviceTest including disposal and re-entry. |
| A22 | A faded first tap could cancel the next held highlight → cancel the pending fade when a new press arrives. | Rapid tap followed by immediate hold. |
| A23 | Reattached/reused indication nodes could keep a prior focus or press → discard interrupted visual state on detach. | Recycle a pressed/focused lazy row, verify next row neutral. |
| A24 | Press glow created a gradient on every frame → retain it per origin/size/tint and animate scale and opacity. | Compare press images, profile actual device allocations. |
| A25 | Non-clickable panels constructed a press interaction source and read indication → allocate/read only for interactive panels. | Count passive card allocations and check clickable cards’ pressed state. |

25 is the count of targeted **candidate** improvements, not verified Android outcomes. Eight have executed host evidence; 17 above still need their Android acceptance (and even the first eight need integration). The 25 JUnit test *methods* are a separate count. The Kotlin parser check is not a build. No emulator, phone, APK, real FPS, Android performance ratio, screen capture or release is claimed in this lane.
