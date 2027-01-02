#!/usr/bin/env bash
# Private source closure only. No public source/binary upload or core binary.
set -euo pipefail
export LC_ALL=C TZ=UTC
umask 022
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_REPOSITORY:-}" = sundaysebasidian-byte/weave-client
test "$(id -u)" != 0
test "$#" = 2
original="$(realpath "$1")"
out="$(realpath "$2")"
root="$(git rev-parse --show-toplevel)"
commit="$(git rev-parse HEAD)"
epoch="$(git show -s --format=%ct HEAD)"
[[ "$commit" =~ ^[0-9a-f]{40}$ && "$epoch" =~ ^[0-9]+$ ]]
test -x "$original" && test -d "$out"
work="$(mktemp -d "$RUNNER_TEMP/weave-source-closure.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
stage="$work/stage"
extract="$work/relocated"
mkdir -m 700 "$stage" "$extract" "$work/meta-home" "$work/offline-home"
git archive HEAD linux LICENSE | tar -xf - -C "$stage"
test "$(sha256sum "$root/linux/ui/Cargo.lock" | awk '{print $1}')" = "$(sha256sum "$stage/linux/ui/Cargo.lock" | awk '{print $1}')"
test -z "$(find "$stage/linux" -type f \( -name mihomo -o -name '*.deb' -o -name '*.apk' \) -print -quit)"
mkdir -m 700 "$stage/.cargo"
(
  cd "$stage"
  cargo vendor --locked --versioned-dirs --manifest-path linux/ui/Cargo.toml vendor >"$work/vendor-suggested.toml"
)
python3 -B - "$stage" "$work/vendor-suggested.toml" <<'PY'
from pathlib import Path
import sys
stage=Path(sys.argv[1])
lines=[x.strip() for x in Path(sys.argv[2]).read_text().splitlines() if x.strip()]
expected=['[source.crates-io]','replace-with = "vendored-sources"','[source.vendored-sources]']
assert lines[:3]==expected and len(lines)==4
assert lines[3] in ('directory = "vendor"',f'directory = "{stage / "vendor"}"')
(stage/".cargo/config.toml").write_text('\n'.join(expected+['directory = "vendor"','[net]','offline = true'])+'\n')
PY
rustc -vV >"$work/toolchain"
target="$(sed -n 's/^host: //p' "$work/toolchain")"
[[ "$target" == x86_64-unknown-linux-gnu || "$target" == aarch64-unknown-linux-gnu ]]
(
  cd "$stage"
  CARGO_HOME="$work/meta-home" CARGO_NET_OFFLINE=true cargo metadata --locked --offline --all-features --format-version 1 --manifest-path linux/ui/Cargo.toml >"$work/all-metadata.json"
  CARGO_HOME="$work/meta-home" CARGO_NET_OFFLINE=true cargo metadata --locked --offline --no-default-features --filter-platform "$target" --format-version 1 --manifest-path linux/ui/Cargo.toml >"$work/active-metadata.json"
  CARGO_HOME="$work/meta-home" CARGO_NET_OFFLINE=true cargo tree --locked --offline --no-default-features -e features --manifest-path linux/ui/Cargo.toml >"$work/default-tree"
)
if grep -Eq 'weave-linux-core-runtime-check|isolated-validation' "$work/default-tree"; then exit 1; fi
python3 -B "$root/linux/source-handoff/inventory.py" "$stage" "$work/all-metadata.json" "$work/active-metadata.json" "$commit" "$target" "$work/toolchain" "$stage/LICENSE-INVENTORY.json"
test -z "$(find "$stage" -type l -print -quit)"
test ! -e "$stage/.cargo/credentials" && test ! -e "$stage/.cargo/credentials.toml"
(
  cd "$stage"
  find . -type f -print0 | sort -z | xargs -0 sha256sum >"$work/source-contents.sha256"
  install -m 644 "$work/source-contents.sha256" SOURCE-CONTENTS.sha256
)
files="$(find "$stage" -type f -printf . | wc -c)"
tar --sort=name --mtime="@$epoch" --owner=0 --group=0 --numeric-owner --format=posix --pax-option=delete=atime,delete=ctime -C "$stage" -cf - . | gzip -n >"$work/source.tar.gz"
echo "WEAVE_SOURCE_ARCHIVE_OK source=$commit target=$target files=$files bytes=$(stat -c %s "$work/source.tar.gz") sha256=$(sha256sum "$work/source.tar.gz" | awk '{print $1}')"
tar -xzf "$work/source.tar.gz" -C "$extract"
test "$(find "$extract" -type f -printf . | wc -c)" = "$files"
test -z "$(find "$extract" -type l -print -quit)"
(
  cd "$extract"
  sha256sum --check --quiet SOURCE-CONTENTS.sha256
)
test -z "$(find "$work/offline-home" -mindepth 1 -print -quit)"
t0="$(date +%s)"
(
  cd "$extract"
  CARGO_HOME="$work/offline-home" CARGO_TARGET_DIR="$work/offline-target" CARGO_NET_OFFLINE=true     cargo build --release --locked --offline --no-default-features --manifest-path linux/ui/Cargo.toml
)
rebuilt="$work/offline-target/release/weave-linux-desktop"
test -x "$rebuilt"
test "$(sha256sum "$extract/linux/ui/Cargo.lock" | awk '{print $1}')" = "$(sha256sum "$root/linux/ui/Cargo.lock" | awk '{print $1}')"
same=no
if cmp -s "$original" "$rebuilt"; then same=yes; fi
echo "WEAVE_OFFLINE_SOURCE_BUILD_GREEN source=$commit target=$target seconds=$(($(date +%s)-t0)) binary_identical=$same original_sha256=$(sha256sum "$original" | awk '{print $1}') rebuilt_sha256=$(sha256sum "$rebuilt" | awk '{print $1}')"
SOURCE_DATE_EPOCH="$epoch" bash "$root/linux/deb/build-deb.sh" "$rebuilt" "$extract" "$commit" "$commit" ci2 "$out/source.deb"
python3 -B "$root/linux/deb/verify-deb.py" "$rebuilt" "$extract" "$root" "$commit" "$commit" ci2 "$epoch" "$out/source.deb"
printf '%s\n' "$commit" >"$out/expected-source"
install -m 755 "$root/linux/deb/run-package.sh" "$out/run-package.sh"
install -m 755 "$root/linux/source-handoff/run-source-launch.sh" "$out/run-source-launch.sh"
