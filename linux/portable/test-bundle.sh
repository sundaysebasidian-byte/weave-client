#!/usr/bin/env bash
set -euo pipefail
root="$(pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
builder="$root/linux/portable/bundle.py"
current="$(git rev-parse HEAD)"
prior=5867119ad68f1a40f6d68599b292443c3120177c
test -x "${WEAVE_PREVIOUS_BINARY:?}"
build() {
  local source="$1" binary="$2" output="$3"
  python3 "$builder" build --repo "$root" --binary "$binary" --source "$source" --packager "$current" --epoch "$(git show -s --format=%ct "$source")" --output "$output"
}
verify() { python3 "$builder" verify "$1" --sha256 "$(sha256sum "$1" | cut -d ' ' -f1)" --destination "$2"; }
build "$current" "$root/linux/ui/target/debug/weave-linux-desktop" "$work/current.tar.gz"
build "$current" "$root/linux/ui/target/debug/weave-linux-desktop" "$work/repeat.tar.gz"
cmp "$work/current.tar.gz" "$work/repeat.tar.gz"
build "$prior" "$WEAVE_PREVIOUS_BINARY" "$work/prior.tar.gz"
verify "$work/current.tar.gz" "$work/current"
verify "$work/prior.tar.gz" "$work/prior"
cmp "$work/current/weave-linux-desktop" "$root/linux/ui/target/debug/weave-linux-desktop"
cmp "$work/prior/weave-linux-desktop" "$WEAVE_PREVIOUS_BINARY"
if python3 "$builder" verify "$work/current.tar.gz" --sha256 "$(printf '%064d' 0)" --destination "$work/invalid"; then exit 1; fi
test ! -e "$work/invalid"
if verify "$work/current.tar.gz" "$work/current"; then exit 1; fi
# Rewrite one member or the manifest / roster using a new outer digest.
# The internal content/architecture and allowlist must still refuse it.
python3 - "$work" <<'PY'
import io,json,sys,tarfile
from pathlib import Path
work=Path(sys.argv[1])
for mode in ("tampered-member","wrong-architecture","unexpected-member","symlink-member"):
    with tarfile.open(work/"current.tar.gz","r:gz") as original, tarfile.open(work/(mode+".tar.gz"),"w:gz") as altered:
        for item in original:
            data=original.extractfile(item).read()
            if mode=="tampered-member" and item.name=="README.txt":
                data+=b"changed"
            if mode=="wrong-architecture" and item.name=="manifest.json":
                meta=json.loads(data)
                meta["architecture"]="arm64" if meta["architecture"]=="amd64" else "amd64"
                data=(json.dumps(meta,sort_keys=True,separators=(",",":"))+"\n").encode("ascii")
            if mode=="symlink-member" and item.name=="README.txt":
                item.type=tarfile.SYMTYPE
                item.linkname="../outside"
                item.size=0
                altered.addfile(item)
                continue
            item.size=len(data)
            altered.addfile(item,io.BytesIO(data))
        if mode=="unexpected-member":
            item=tarfile.TarInfo("../outside")
            item.size=1
            altered.addfile(item,io.BytesIO(b"x"))
PY
for mode in tampered-member wrong-architecture unexpected-member symlink-member; do
  if verify "$work/$mode.tar.gz" "$work/$mode"; then exit 1; fi
  test ! -e "$work/$mode"
done
test ! -e "$work/outside"
echo WEAVE_PORTABLE_BUNDLE_ADVERSE_GREEN checksum member-digest wrong-architecture unsafe-path symlink-member existing-destination same-input-determinism
WEAVE_CURRENT_BINARY="$work/current/weave-linux-desktop" WEAVE_CURRENT_INSTALLER="$work/current/install-local.py" WEAVE_PREVIOUS_BINARY="$work/prior/weave-linux-desktop" bash linux/ui/test-install.sh
echo WEAVE_PORTABLE_BUNDLE_NATIVE_GREEN verified-extracted-archive prior-current-launch reversible-rollback uninstall-config-retained
# No upload from the public source repository. Archives are ephemeral.
