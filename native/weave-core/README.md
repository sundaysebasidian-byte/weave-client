# Weave Core · Rust research

Isolated, experimental TCP engine. This branch has no app integration, installer, signing, update channel or release jobs. Do not use it for daily traffic. Only use synthetic profiles in a disposable test environment.

Use `cargo test --release --locked --offline` here. The library and localhost-only CLI use the Rust standard library. All transport tests use loopback. The Android job builds ARM64 and runs on an x86_64 emulator.
