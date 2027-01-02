#!/usr/bin/env bash
set -Eeuo pipefail
trap 'printf "WEAVE_CORE_CUSTODY_ASSERT_FAILED line=%s command=%s\n" "$LINENO" "$BASH_COMMAND" >&2' ERR

if [[ "${1:-}" == user ]]; then
  case "${2:-}" in missing|verified|unsafe|wrong-digest|wrong-architecture) ;; *) exit 1;; esac
  phase="$2"
  test "$(id -u)" = 10001
  test "$(cat "$WEAVE_SMOKE_ROOT/test-only")" = WEAVE_LINUX_SYNTHETIC_TEST_ONLY
  test "$XDG_CONFIG_HOME" = "$WEAVE_SMOKE_ROOT/config"
  export GDK_BACKEND=x11 GSK_RENDERER=cairo
  log="$WEAVE_SMOKE_ROOT/custody-$phase.log"
  app=''
  cleanup() {
    if [[ -n "$app" && -e "/proc/$app/exe" ]] &&
       [[ "$(readlink "/proc/$app/exe" 2>/dev/null || true)" == /usr/bin/weave-linux-desktop ]]; then
      kill "$app" 2>/dev/null || true
      wait "$app" 2>/dev/null || true
    fi
  }
  trap cleanup EXIT
  WEAVE_UI_SMOKE="core-custody-$phase" /usr/bin/weave-linux-desktop >"$log" 2>&1 &
  app=$!
  ready=0
  for _ in $(seq 1 150); do
    if grep -Fq 'WEAVE_CORE_CUSTODY_NATIVE_UI_OK' "$log"; then ready=1; break; fi
    if ! kill -0 "$app" 2>/dev/null; then break; fi
    sleep 0.1
  done
  cat "$log"
  test "$ready" = 1
  case "$phase" in
    missing) expected=Missing;;
    verified) expected=Verified;;
    unsafe) expected=UnsafeCustody;;
    wrong-digest) expected=WrongDigest;;
    wrong-architecture) expected=WrongArchitecture;;
  esac
  grep -Fxq "WEAVE_CORE_CUSTODY_NATIVE_UI_OK $expected read-only-no-execution" "$log"
  grep -Fxq "WEAVE_SAVED_READINESS_NATIVE_OK $expected exact-template read-only-no-execution" "$log"
  grep -Fxq "WEAVE_SAVED_READINESS_STALE_CLEARED exact-snapshot unchanged-by-check" "$log"
  grep -Fxq "WEAVE_HOME_TEMPLATE_NATIVE_CUSTODY_OK $expected visible-home actual-saved-template read-only-no-execution" "$log"
  grep -Fxq "WEAVE_HOME_TEMPLATE_NATIVE_STALE_OK exact-outside-change no-write reapply-required" "$log"
  mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
  test "${#windows[@]}" = 1
  window="${windows[0]}"
  test "$(xdotool getwindowpid "$window")" = "$app"
  test "$(readlink "/proc/$app/exe")" = /usr/bin/weave-linux-desktop
  test "$(awk '/^Uid:/{print $3}' "/proc/$app/status")" = 10001
  if [[ "$phase" == verified && ! -e "$WEAVE_SMOKE_ROOT/custody-verified.jpg" ]]; then
    import -window "$window" "$WEAVE_SMOKE_ROOT/custody-verified.png"
    test "$(identify -format '%wx%h' "$WEAVE_SMOKE_ROOT/custody-verified.png")" = 1120x760
    convert "$WEAVE_SMOKE_ROOT/custody-verified.png" -strip -quality 78 "$WEAVE_SMOKE_ROOT/custody-verified.jpg"
    sha256sum "$WEAVE_SMOKE_ROOT/custody-verified.jpg"
    echo WEAVE_CORE_CUSTODY_SCREEN_BEGIN
    base64 -w 120 "$WEAVE_SMOKE_ROOT/custody-verified.jpg"
    echo WEAVE_CORE_CUSTODY_SCREEN_END
  fi
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers ctrl+q
  ready=0
  for _ in $(seq 1 100); do
    if ! kill -0 "$app" 2>/dev/null; then ready=1; break; fi
    sleep 0.1
  done
  test "$ready" = 1
  wait "$app"
  app=''
  exit
fi

# All root-level operations are solely inside the disposable network-none
# package manager acceptance container, never user/host/VPS services.
test "$(id -u)" = 0
test "$(ls -1 /sys/class/net)" = lo
test -f /fixture/current.deb
test -f /fixture/core-ci1.deb && test -f /fixture/core-ci2.deb
pkg=weave-linux-prototype-core
path=/usr/libexec/weave-linux-prototype/core/mihomo
identity=/usr/share/$pkg/CORE-ID
doc=/usr/share/doc/$pkg/copyright
test ! -e "$path"
test ! -e /usr/bin/weave-linux-desktop
work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
backup="$(mktemp /tmp/weave-fixed-core.XXXXXXXX)"
trap 'rm -rf -- "$work"; rm -f -- "$backup"' EXIT
mkdir -m 700 "$work/home" "$work/config" "$work/cache" "$work/data" "$work/runtime"
(umask 077; printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$work/test-only")
(umask 077; printf '%s' 'local-custody-preserve-sentinel' >"$work/config/sentinel")
chown -R 10001:10001 "$work"
for deb in /fixture/core-ci1.deb /fixture/core-ci2.deb; do
  test "$(dpkg-deb -f "$deb" Package)" = "$pkg"
  test "$(dpkg-deb -f "$deb" Architecture)" = "$(dpkg --print-architecture)"
  control="$(dpkg-deb --ctrl-tarfile "$deb" | tar -tf -)"
  test "$(printf '%s\n' "$control" | grep -cE '^\./(control|md5sums)$')" = 2
  if printf '%s\n' "$control" | grep -Eq '(postinst|preinst|prerm|postrm|conffiles)'; then exit 1; fi
  content="$(dpkg-deb --fsys-tarfile "$deb" | tar -tf -)"
  if printf '%s\n' "$content" | grep -Eq '^\./(etc/|lib/systemd/|usr/lib/systemd/)|\.service$'; then exit 1; fi
  test "$(printf '%s\n' "$content" | grep -cE 'mihomo$')" = 1
done
run_user() {
  setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
    env HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_DATA_HOME="$work/data" XDG_CACHE_HOME="$work/cache" XDG_RUNTIME_DIR="$work/runtime" WEAVE_SMOKE_ROOT="$work" \
    dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' bash /fixture/run-custody.sh user "$1"
}
verify_package() {
  test "$(dpkg-query -W -f '${Version}' "$pkg")" = "1.19.35~$1"
  test "$(stat -c '%u:%g:%a:%h' "$path")" = 0:0:755:1
  test "$(stat -c %s "$path")" = "$(sed -n 's/^binary_bytes=//p' "$identity")"
  test "$(sha256sum "$path" | awk '{print $1}')" = "$(sed -n 's/^binary_sha256=//p' "$identity")"
  grep -Fxq "package_revision=$1" "$identity"
  grep -Fxq "source_commit=af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0" "$identity"
  grep -Fxq "license_blob=f288702d2fa16d3cdf0035b15a9fcbc552cd88e7" "$identity"
  grep -Fq "GNU GENERAL PUBLIC LICENSE" "$doc"
  test -z "$(dpkg --verify "$pkg")"
  echo "WEAVE_CORE_CUSTODY_PACKAGE_VERIFIED revision=$1 arch=$(dpkg --print-architecture)"
}

dpkg -i /fixture/current.deb
run_user missing
dpkg -i /fixture/core-ci1.deb
verify_package ci1
run_user verified
dpkg -i /fixture/core-ci2.deb
verify_package ci2
run_user verified
echo WEAVE_CORE_CUSTODY_OPTIONAL_UPGRADE_OK same-locked-binary-distinct-package-revision

# The default app must reject unsafe mode, owner and symlink, and distinct
# architecture and digest corruption without executing the inspected file.
install -m 600 "$path" "$backup"
chmod 0777 "$path"
run_user unsafe
chmod 0755 "$path"
ln "$path" "$path.hardlink"
run_user unsafe
rm -- "$path.hardlink"
chown 10001:10001 "$path"
run_user unsafe
chown 0:0 "$path"
rm -- "$path"
ln -s "$backup" "$path"
run_user unsafe
rm -- "$path"
install -m 755 "$backup" "$path"
case "$(dpkg --print-architecture)" in
  amd64) printf '\267\000' | dd of="$path" bs=1 seek=18 conv=notrunc status=none ;;
  arm64) printf '\076\000' | dd of="$path" bs=1 seek=18 conv=notrunc status=none ;;
  *) exit 1 ;;
esac
run_user wrong-architecture
install -m 755 "$backup" "$path"
original="$(od -An -tu1 -j64 -N1 "$path" | tr -d '[:space:]')"
if [[ "$original" == 1 ]]; then printf '\002'; else printf '\001'; fi | dd of="$path" bs=1 seek=64 conv=notrunc status=none
run_user wrong-digest
install -m 755 "$backup" "$path"
verify_package ci2
run_user verified
dpkg -r "$pkg"
test ! -e "$path" && test ! -e "$identity"
run_user missing
test "$(cat "$work/config/sentinel")" = local-custody-preserve-sentinel
test -x /usr/bin/weave-linux-desktop
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "unexpected core process" >&2; exit 1; fi
done
echo WEAVE_CORE_CUSTODY_NATIVE_GREEN actual-dpkg-optional-install-upgrade-uninstall missing-verified-unsafe-arch-digest no-core-execution
