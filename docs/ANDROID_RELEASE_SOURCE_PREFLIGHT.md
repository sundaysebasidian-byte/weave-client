# Android release source preflight

An owned daily Android release candidate is not interchangeable with its tested
PR integration commit. The two commit IDs are normally different; their full
Git trees must be identical. An unintegrated base can change the tested tree
even when all Android files happen to match.

The existing lightweight Android change-scope job now checks the exact raw
checkout, ordered parents and candidate head tree for the owned daily release
lane before build or managed device work. The unsigned signing intake repeats
the same check at its own exact checkout. The normal GitHub checkout needs
the parent commit object (depth 2). No additional device, signing or network
privilege is required. A mismatch calls for integrating the current approved
base through the normal branch workflow and qualifying a fresh exact candidate,
not replacing a receipt or accepting a similar tree.

After the ordinary merge and native receipt are available, an owner may also
run the offline pre-sign source check against **fresh official readbacks**:

    python3 -I -B tools/check-android-pre-sign-source.py --evidence source-evidence.json --native-compact full-native-receipt.zip

The input is explicitly supplied, not fetched. Its top-level schema is
`weave-android-pre-sign-source-v1`, with objects `pin` and `observed`.
Use exact source/producer/receipt pins from the reviewed candidate, and the
actual currently observed public repository metadata. The pin fields are:

- `head`, `checkout`, `tree`, `parents` (ordered base, head), `main` (the exact intended merged commit)
- `version_code`, `source_run`, `producer_job`, `artifact_id`, `artifact_sha256`, `artifact_bytes`, `apk_sha256`
- `native_run`, `native_compact_sha256`, `native_compact_bytes`, `roster_sha256`
- `previous_release_id`, `previous_asset_id`, `previous_asset_sha256`, `previous_asset_bytes`

The observed fields use the original official JSON shapes: `head`, `checkout`
and `main` Git commit objects; `main_ref` current main ref; `source_run`,
`source_job` and `artifact` official run/job/intake artifact; `latest_release`
current published adjacent release. Set an unavailable intake artifact to null;
it is a refusal, not an inferred pass. The compact native ZIP is the existing
actual bounded receipt and roster artifact, not a rebuilt substitute. The
command checks its exact bytes, source/native binding, green counts and roster.
It reports independent mismatch categories without logging input contents.

This is a **read-only fail-fast check**, not authority to sign, publish or
reuse a stale native result. It does not replace the existing independent
signing, provider, original-signed upgrade or public release gates. Re-read the
actual main ref immediately before the existing release request; do not proceed
on missing evidence or a moved ref.
