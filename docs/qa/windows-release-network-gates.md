# Windows release: browser, network and upgrade gates

A green build answers “can this package be built?” A working browser, a reachable proxy exit, and successful Windows proxy takeover are three different claims. Record each result against one immutable candidate SHA and installer hash. Do not copy production profiles or keys into CI.

## 1. Repeatable browser control (no system changes)

With the supported .NET SDK, the repository-pinned Windows x64 Mihomo and a machine installation of Google Chrome, run:

```powershell
dotnet run --project windows/tests/Weave.BrowserPathProbe -c Release -- "D:\test-tools\mihomo.exe" "D:\test-results\weave-browser-run-01"
```

The result directory must not already exist. No proxy settings, services, adapters, trusted roots, or browser profiles are installed or changed. This is an opt-in check; it downloads no browser/core and does not run in the ordinary unit suite. Chrome opens six empty headless profiles. A private runtime accepts only a fixed-node HTTP relay and two loopback page origins; no public website or personal subscription is needed.

| Origin | Healthy | Forced failure | Recovery |
| --- | --- | --- | --- |
| IPv4 only (`127.0.0.1`) | Fresh JavaScript marker at browser, matching request at relay and origin | Exact request receives relay 503, no marker or origin hit | New marker and matching request |
| IPv6 only (`[::1]`) | Same, independent IPv6 socket | Same, independent IPv6 socket | Same, independent IPv6 socket |

`browser-path.json` identifies the browser version, core digest, each phase and temporary-profile cleanup. Inspect the counts, not Chrome’s process exit code: a browser can exit normally after rendering an error. Preconnections and favicons are not counted. Two forced timing interleavings also check that a delayed response cannot supply evidence for a later phase. Missing Chrome/core, renderer failure, or unavailable IPv6 leaves the gate incomplete; none proves a production outage. The result is a **browser-scoped HTTP loopback test**, not an outside HTTPS test, a TUN test, or a signed installer test.

## 2. Real network on an approved disposable Windows environment

Use an isolated ordinary test account, an authorized non-personal test subscription, a known-good dual-stack upstream, and controlled IPv4-only/IPv6-only HTTPS origins. Keep real addresses and credentials out of artifacts: retain only family, status, elapsed time, and a per-run challenge verdict. Stop rather than modifying unrelated network clients or unlocking a daily device’s proxy/TUN settings.

1. **Baseline:** verify each origin from a known-good path, including ordinary TLS validation and expected nonce. Record proximal and egress reachability separately. A missing ISP IPv6 route does not by itself imply the selected proxy lacks IPv6 egress.
2. **Explicit Weave proxy:** from the same disposable machine, make independent requests to the two origins through Weave’s actual mixed port. Check TLS, returned nonces and server-observed address family; merely exercising TCP to the same local port twice does not establish either public egress family. Distinguish the client’s local connection family from the proxy exit’s.
3. **System proxy inheritance:** only when authorized for this specific machine, use a fresh ordinary browser with no proxy override, activate Weave through its normal UI, and repeat. If the explicit client passes but the ordinary browser fails, examine proxy ownership/PAC and browser policy before blaming nodes.
4. **TUN:** only on an approved disposable host, separately verify each genuine protocol route and DNS outcome, then disconnect and verify restoration. If the proxy checks succeed but only TUN fails, inspect the TUN/service path. Keep mixed-port, TUN, and DNS results separate.
5. **Return to baseline:** stop Weave, reopen the clean browser, and verify the original network behavior and ownership were restored. If an independent control is unavailable, report “not tested,” not “passed.”

## 3. Signed upgrade and public release

The Windows-preview CI exercises native startup and controls, isolated service behavior, clean installation, upgrade and injected activation rollback. These are valuable. A disposable-runner success or a CI artifact ZIP digest does **not** authenticate the production installer.

- Inspect the installer evidence manifest’s `sourceCommit`. A PR runner often checks out the synthetic merge commit; verify its Git tree against the frozen candidate, not just the branch head displayed by GitHub. Keep CI package hashes separate from the extracted EXE hash.
- With the approved original key on its original machine, sign the verified candidate and stage its Windows update feed locally. Verify the signer identity matches the prior enrolled package, the executable version and SHA-256 match the feed, and the independent UpdateProbe accepts the package.
- On a disposable host, test upgrade **from the prior public signed version** and rollback/restore with a harmless profile sentinel. Verify ordinary-user launch, service ownership, retained test profile, valid candidate update detection, and restoration. Do not overwrite a daily installation just to mark this box.
- After all required checks and an independent review, follow [Windows stable updates](../../windows/releases/README.md). Publish the exact Windows-tagged artifact, download and hash the public EXE, then update the feed as documented. Never promote an unverified archive, move an immutable tag, or replace an existing release asset.
