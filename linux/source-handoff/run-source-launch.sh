#!/usr/bin/env bash
# Private package launch of the actual relocated offline-build binary.
set -Eeuo pipefail
trap 'printf "WEAVE_SOURCE_LAUNCH_ASSERT_FAILED line=%s\n" "$LINENO" >&2' ERR
test "$(id -u)" = 0
test "$(ls -1 /sys/class/net)" = lo
test -f /fixture/source.deb
test ! -e /usr/bin/weave-linux-desktop
test ! -e /usr/libexec/weave-linux-prototype/core/mihomo
pkg=weave-linux-prototype
identity="/usr/share/$pkg/BUILD-ID"
work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
trap 'rm -rf -- "$work"' EXIT
mkdir -m 700 "$work/home" "$work/config" "$work/cache" "$work/data" "$work/runtime"
(umask 077; printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$work/test-only")
chown -R 10001:10001 "$work"
dpkg -i /fixture/source.deb
test "$(dpkg-query -W -f '${Version}' "$pkg")" = '0.1.0~ci2'
test -z "$(dpkg --verify "$pkg")"
(cd /; md5sum --check "/var/lib/dpkg/info/$pkg.md5sums")
test "$(sed -n 's/^source=//p' "$identity")" = "$(cat /fixture/expected-source)"
test "$(sed -n 's/^packaging_source=//p' "$identity")" = "$(cat /fixture/expected-source)"
test "$(sha256sum /usr/bin/weave-linux-desktop | awk '{print $1}')" = "$(sed -n 's/^binary_sha256=//p' "$identity")"
desktop-file-validate /usr/share/applications/io.weave.client.linux.prototype.desktop
appstreamcli validate --no-net /usr/share/metainfo/io.weave.client.linux.prototype.metainfo.xml
# Reuse the actual ordinary GIO launch, owned window/UID and keyboard close
# acceptance from the existing package gate, not a mocked executable.
setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
  env HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache" XDG_DATA_HOME="$work/data" XDG_RUNTIME_DIR="$work/runtime" WEAVE_SMOKE_ROOT="$work" \
  dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' bash /fixture/run-package.sh user new
dpkg --remove "$pkg"
dpkg --purge "$pkg"
test ! -e /usr/bin/weave-linux-desktop
test ! -e "$identity"
test ! -e /usr/libexec/weave-linux-prototype/core/mihomo
echo WEAVE_OFFLINE_SOURCE_PACKAGE_NATIVE_GREEN exact-relocated-build dpkg-installed rootless-gio-keyboard-close removed no-core
