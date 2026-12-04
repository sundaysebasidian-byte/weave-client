# Main-tab fling check

Use only an authorized **test device** with Weave open, no modal dialog, and the same fixture,
settings, power state, orientation and brightness on both builds. A live subscription or VPN
connection is not needed. Use real 120 Hz hardware to investigate a high-refresh issue;
an emulator can exercise the interaction, not establish physical display performance.

For Home, Routes, Subscriptions and Settings in turn, warm the page, then scroll up and down
three times at the same speed. Populate enough **synthetic** rows where applicable. If a page
does not overflow, mark it not scrollable on this fixture; do not count that as a smooth fling.
For reproducibility, e.g. on a 1080x2400 test display after selecting the page:
```sh
adb -s "$SERIAL" shell dumpsys gfxinfo io.weave.client.next reset >/dev/null
adb -s "$SERIAL" shell 'for i in 1 2 3; do input swipe 540 1650 540 650 120; sleep 0.4; input swipe 540 650 540 1650 120; sleep 0.4; done'
adb -s "$SERIAL" shell dumpsys gfxinfo io.weave.client.next framestats | python3 tools/perf/fling_frames.py
```
Choose coordinates inside the scroll content (not the dock or primary action) for your device.
Record the page, fixture, build, model, refresh setting, sample size and number of runs. Compare
p50/p95 and late frames with known deadlines across repeated, alternating builds. Android keeps
a bounded frame history; this characterizes the recent window, not every frame of a long run.

The report keeps windows separate and drops incomplete and flagged rows. A missing timing field
is unknown, never interpreted as zero missed frames. "near_120hz_budget" counts rows with
7.9–8.8 ms **frame intervals**, not delivered FPS. Display policy, app work and compositor
presentation are distinct. Use a system frame timeline trace to confirm physical presentation.
