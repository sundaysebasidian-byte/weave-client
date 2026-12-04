# Android interface copy audit

Scope: Android application, baseline `a9eeeab9`. The review covered the UI source tree (including 66 files declaring composables), the default string-resource groups, and the corresponding Simplified Chinese strings. It followed the actual rendered call sites as well as the legacy exact-string translation tables. Static source review does not substitute for an emulator walkthrough.

| Rendered surface | What changed |
| --- | --- |
| Network & privacy, IP details | Label the measured browser as Weave’s built-in browser. Distinguish a redirect from a verified destination. Identify local configuration, previous measurements and third-party estimates. Replace the empty-state site list with the action. |
| Browser lab | Correct a stale disclosure: the probe creates a peer connection with an empty ICE-server list. An empty candidate list is inconclusive. Identify when links open a test in the system browser, rather than describing what every other browser might do. |
| Connection trace and insights | Keep the distinction between app/port observations and actual routing-rule evidence. Explain that history counts sampled changes and never includes addresses, app IDs or rule contents. |
| VPN settings and app updates | Give the two Android settings needed for lockdown. Explain who checks updates, what can be disabled and who downloads/installs the package. |
| Migration and QR | Provide a next action after parsing, simplify the unsupported Karing fallback, and retain the on-device scanner notice. |
| Subscription probes and node history | Label missing measurements directly; an HTTP request count is not packet loss. Explain local retention before opting in. |
| LAN sharing and core-version details | Retain the unencrypted local-link warning; clarify which connections are counted and identify the provenance of the runtime version. |
| Routing, local rules and chains | Show the traffic path, present a useful first rule, and label a failed repair as failed even when diagnostic output follows it. |
| Profile recovery, local DNS and link history | Preserve data-recovery instructions, source and retention boundaries. Distinguish old observations from current network state. |
| In-app guide | Tell users which query was tested and when to retest. |

The new 24 Android resource IDs are present in all 11 resource configurations. Existing source-language lookup tables remain intact for compatibility. Other labels, technical identifiers, consent, quotas, irreversible-action confirmations and third-party exposure notices were not removed just for brevity. No wording claims device-wide privacy, successful reconnection, a measured packet loss rate or absence of leaks.

Verification: `python3 tools/test-interface-copy.py` checks resource coverage, format parity, rendering sites, and the local ICE disclosure; the existing Compose catalog and dynamic inventory checks cover the retained legacy translations. The Android build-tools resource compiler also compiled the complete `app/src/main/res` tree. App rendering and layout are separate integrated release checks.
