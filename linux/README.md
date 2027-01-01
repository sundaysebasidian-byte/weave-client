# Linux desktop foundation (development draft)

This crate contains only a deterministic desktop state/presentation model. It does not create a proxy, contact a server, start or stop a process, change network settings, or provide an installable client. Observations supplied by tests are synthetic and must not be reported as a verified connection.

The model separates requested and observed state, tracks an opaque attempt and check identity, rejects stale completions, retains the active selection until a stop is observed, and requires a fresh explicit check before showing a verified state. A future native UI should use this single presentation model rather than infer state from button clicks. Native runtime integration, UI, secure data storage, actual connection acceptance, packaging, upgrade and performance tests remain separate work.

Run the dependency-free unit tests with `cargo test --offline --locked --manifest-path linux/Cargo.toml -- --nocapture`. No private configuration, credentials, endpoint or third-party data is needed. The draft is not a release.
