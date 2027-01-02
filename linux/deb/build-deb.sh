#!/usr/bin/env bash
# CI-only: construct a development .deb from an exact local default-feature ELF.
set -euo pipefail
export LC_ALL=C TZ=UTC
umask 022
if [[ "$#" != 6 ]]; then
  echo "Usage: build-deb.sh BINARY SOURCE_ROOT BINARY_SOURCE_SHA PACKAGING_SOURCE_SHA ci1|ci2 OUTPUT.deb" >&2
  exit 2
fi
binary="$(realpath "$1")"
source="$(realpath "$2")"
commit="$3"
packaging_commit="$4"
stage="$5"
output="$(realpath -m "$6")"
here="$(cd "$(dirname "$0")" && pwd)"
test -f "$binary" && test -x "$binary"
test -f "$source/LICENSE"
test ! -e "$output"
[[ "$commit" =~ ^[a-f0-9]{40}$ && "$packaging_commit" =~ ^[a-f0-9]{40}$ ]]
case "$stage" in ci1|ci2) ;; *) exit 2;; esac
arch="$(dpkg --print-architecture)"
case "$arch" in amd64|arm64) ;; *) echo "unsupported development architecture" >&2; exit 2;; esac
epoch="${SOURCE_DATE_EPOCH:?provide exact source commit time}"
[[ "$epoch" =~ ^[0-9]+$ ]]
version="0.1.0~$stage"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
root="$work/debian/weave-linux-prototype"
mkdir -p "$root/DEBIAN" "$root/usr/bin" "$root/usr/share/applications" \
  "$root/usr/share/icons/hicolor/scalable/apps" "$root/usr/share/metainfo" "$root/usr/share/doc/weave-linux-prototype" "$root/usr/share/weave-linux-prototype"
install -m 755 "$binary" "$root/usr/bin/weave-linux-desktop"
install -m 644 "$source/linux/ui/prototype-icon.svg" "$root/usr/share/icons/hicolor/scalable/apps/io.weave.client.linux.prototype.svg"
install -m 644 "$here/io.weave.client.linux.prototype.desktop" "$root/usr/share/applications/io.weave.client.linux.prototype.desktop"
date_utc="$(date -u -d "@$epoch" +%F)"
sed -e "s/@VERSION@/0.1.0-$stage/g" -e "s/@DATE@/$date_utc/g" \
  "$here/io.weave.client.linux.prototype.metainfo.xml.in" >"$root/usr/share/metainfo/io.weave.client.linux.prototype.metainfo.xml"
cat >"$root/usr/share/doc/weave-linux-prototype/copyright" <<'COPY'
Source: https://github.com/sundaysebasidian-byte/weave-client
Project: Weave Linux development prototype
License: GPL-3.0-or-later
The complete project license follows below. The newly authored factual
AppStream metadata is CC0-1.0; this does not change the project code license.
This ephemeral CI package is not a formal release or a distribution submission.
COPY
printf '\n' >>"$root/usr/share/doc/weave-linux-prototype/copyright"
cat "$source/LICENSE" >>"$root/usr/share/doc/weave-linux-prototype/copyright"
sha="$(sha256sum "$root/usr/bin/weave-linux-desktop" | awk '{print $1}')"
printf 'source=%s\npackaging_source=%s\nsource_date_epoch=%s\nversion=%s\narchitecture=%s\nbinary_sha256=%s\n' "$commit" "$packaging_commit" "$epoch" "$version" "$arch" "$sha" >"$root/usr/share/weave-linux-prototype/BUILD-ID"
# dpkg-shlibdeps uses the installed official shared-library symbols metadata.
cat >"$work/debian/control" <<'SRC'
Source: weave-linux-prototype
Section: utils
Priority: optional
Maintainer: Weave CI fixture <weave-ci@example.invalid>
Standards-Version: 4.6.2

Package: weave-linux-prototype
Architecture: any
Depends: ${shlibs:Depends}
Description: Weave Linux development presentation preview
 Local synthetic desktop interaction only.
SRC
deps="$(cd "$work"; dpkg-shlibdeps -O -e"$root/usr/bin/weave-linux-desktop" | sed -n 's/^shlibs:Depends=//p')"
test -n "$deps"
[[ "$deps" == *libgtk-4-1* ]]
[[ "$deps" != *$'\n'* ]]
size="$(du -sk "$root/usr" | awk '{print $1}')"
cat >"$root/DEBIAN/control" <<CONTROL
Package: weave-linux-prototype
Version: $version
Architecture: $arch
Maintainer: Weave CI fixture <weave-ci@example.invalid>
Section: utils
Priority: optional
Installed-Size: $size
Depends: $deps
Homepage: https://github.com/sundaysebasidian-byte/weave-client
Description: Weave Linux development presentation preview
 Native desktop interface for local synthetic testing only.
 Not a released VPN or proxy client; no system network changes.
CONTROL
(cd "$root"; find usr -type f -print0 | sort -z | xargs -0 md5sum > DEBIAN/md5sums)
desktop-file-validate "$root/usr/share/applications/io.weave.client.linux.prototype.desktop"
mkdir -p "$(dirname "$output")"
# Normalize every staged file and directory rather than rely on build wall time.
find "$root" -exec touch -h -d "@$epoch" {} +
dpkg-deb --root-owner-group --build "$root" "$output"
test "$(dpkg-deb -f "$output" Version)" = "$version"
test "$(dpkg-deb -f "$output" Architecture)" = "$arch"
dpkg-deb -c "$output"
echo "WEAVE_DEB_BUILT source=$commit packaging_source=$packaging_commit source_date_epoch=$epoch arch=$arch version=$version binary_bytes=$(stat -c %s "$binary") package_bytes=$(stat -c %s "$output") binary_sha256=$sha"
sha256sum "$output"
