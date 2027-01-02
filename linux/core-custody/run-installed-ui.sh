#!/usr/bin/env bash
set -Eeuo pipefail
trap 'printf "WEAVE_INSTALLED_UI_ASSERT_FAILED line=%s\n" "$LINENO" >&2' ERR
# Separate disposable container, never install on the host or default app.
test "$(id -u)" = 0
test "$(ls -1 /sys/class/net)" = lo
test ! -e /fixture/mihomo
test ! -e /usr/bin/weave-linux-desktop
test -x /fixture/current
test -x /fixture/weave-linux-installed-ui
test -f /fixture/core-ci2.deb
pkg=weave-linux-prototype-core
path=/usr/libexec/weave-linux-prototype/core/mihomo
identity=/usr/share/$pkg/CORE-ID
test ! -e "$path"
runtime="$(mktemp -d /tmp/weave-installed-ui-runtime.XXXXXXXX)"
trap 'rm -rf -- "$runtime"' EXIT
# Both requests are refused before GTK. The ordinary release has no
# execution feature; the private binary also requires its explicit guard.
if WEAVE_UI_SMOKE=core-ui-installed WEAVE_UI_INSTALLED_FIXTURE=1 /fixture/current >"$runtime/default.log" 2>&1; then exit 1; fi
grep -Fq 'private fixture root' "$runtime/default.log"
if WEAVE_UI_SMOKE=core-ui-installed /fixture/weave-linux-installed-ui >"$runtime/private.log" 2>&1; then exit 1; fi
grep -Fq 'private fixture root' "$runtime/private.log"
echo WEAVE_INSTALLED_UI_GUARD_OK default-no-feature private-missing-guard
dpkg -i /fixture/core-ci2.deb
check_package(){
  test "$(dpkg-query -W -f '${Version}' "$pkg")" = 1.19.35~ci2
  test "$(stat -c '%u:%g:%a:%h' "$path")" = 0:0:755:1
  test "$(sha256sum "$path" | awk '{print $1}')" = "$(sed -n 's/^binary_sha256=//p' "$identity")"
  grep -Fxq 'package_revision=ci2' "$identity"
  test -z "$(dpkg --verify "$pkg")"
}
check_package
initial="$(stat -c '%d:%i:%s' "$path")"
session="$(mktemp -d /tmp/weave-installed-ui-session.XXXXXXXX)"
chown 10001:10001 "$session"
trap 'rm -rf -- "$runtime" "$session"' EXIT
setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
  env HOME=/tmp XDG_RUNTIME_DIR="$session" \
  dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' bash /fixture/run-core-ui.sh installed
check_package
test "$(stat -c '%d:%i:%s' "$path")" = "$initial"
dpkg -r "$pkg"
test ! -e "$path" && test ! -e "$identity"
echo WEAVE_INSTALLED_UI_PACKAGE_GREEN actual-installed-core unchanged-digest-inode uninstall-default-no-execution
