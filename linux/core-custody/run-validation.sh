#!/usr/bin/env bash
set -Eeuo pipefail
trap 'printf "WEAVE_INSTALLED_VALIDATION_ASSERT_FAILED line=%s\n" "$LINENO" >&2' ERR
# Independent disposable package container. The previous default desktop
# custody journey remains a separate no-execution container.
test "$(id -u)" = 0
test "$(ls -1 /sys/class/net)" = lo
test -f /fixture/core-ci1.deb && test -f /fixture/core-ci2.deb
test -x /fixture/installed-validation-check
test ! -e /usr/bin/weave-linux-desktop
pkg=weave-linux-prototype-core
path=/usr/libexec/weave-linux-prototype/core/mihomo
identity=/usr/share/$pkg/CORE-ID
test ! -e "$path"
work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
backup="$(mktemp /tmp/weave-installed-core.XXXXXXXX)"
validator=''
cleanup(){
  if [[ -n "$validator" ]]; then kill "$validator" 2>/dev/null || true; wait "$validator" 2>/dev/null || true; fi
  rm -rf -- "$work";rm -f -- "$backup"
}
trap cleanup EXIT
mkdir -m 700 "$work/home" "$work/config"
(umask 077; printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$work/test-only")
(umask 077; printf '%s' 'local-installed-validation-preserve-sentinel' >"$work/config/sentinel")
chown -R 10001:10001 "$work"
run_case(){
  local label="$1" mode="$2" expected="$3"
  if ! setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
    env HOME="$work/home" XDG_CONFIG_HOME="$work/config" WEAVE_SMOKE_ROOT="$work" \
    /fixture/installed-validation-check "$mode" >"$work/$label.log" 2>&1; then
    cat "$work/$label.log";return 1
  fi
  cat "$work/$label.log"
  grep -Fxq "$expected" "$work/$label.log"
}
check_package(){
  test "$(dpkg-query -W -f '${Version}' "$pkg")" = "1.19.35~$1"
  test "$(stat -c '%u:%g:%a:%h' "$path")" = 0:0:755:1
  test "$(sha256sum "$path" | awk '{print $1}')" = "$(sed -n 's/^binary_sha256=//p' "$identity")"
  test -z "$(dpkg --verify "$pkg")"
}
validated='WEAVE_INSTALLED_VALIDATION_OK descriptor-bound exact-saved-typed-valid malformed-rejected no-listener-retained child-reaped'
run_case missing missing 'WEAVE_INSTALLED_VALIDATION_REFUSED Missing before-execution'
dpkg -i /fixture/core-ci1.deb
check_package ci1
run_case first-valid validate "$validated"
dpkg -i /fixture/core-ci2.deb
check_package ci2
run_case upgraded-valid validate "$validated"
echo WEAVE_INSTALLED_VALIDATION_UPGRADE_OK exact-typed-validation-both-package-revisions

install -m 600 "$path" "$backup"
chmod 0777 "$path"
run_case unsafe-mode unsafe 'WEAVE_INSTALLED_VALIDATION_REFUSED UnsafeCustody before-execution'
chmod 0755 "$path"
ln "$path" "$path.hardlink"
run_case unsafe-link unsafe 'WEAVE_INSTALLED_VALIDATION_REFUSED UnsafeCustody before-execution'
rm -- "$path.hardlink"
chown 10001:10001 "$path"
run_case unsafe-owner unsafe 'WEAVE_INSTALLED_VALIDATION_REFUSED UnsafeCustody before-execution'
chown 0:0 "$path"
rm -- "$path"
ln -s "$backup" "$path"
run_case unsafe-symlink unsafe 'WEAVE_INSTALLED_VALIDATION_REFUSED UnsafeCustody before-execution'
rm -- "$path"
install -m 755 "$backup" "$path"
case "$(dpkg --print-architecture)" in
  amd64) printf '\267\000' | dd of="$path" bs=1 seek=18 conv=notrunc status=none ;;
  arm64) printf '\076\000' | dd of="$path" bs=1 seek=18 conv=notrunc status=none ;;
  *) exit 1 ;;
esac
run_case wrong-architecture wrong-architecture 'WEAVE_INSTALLED_VALIDATION_REFUSED WrongArchitecture before-execution'
install -m 755 "$backup" "$path"
original="$(od -An -tu1 -j64 -N1 "$path" | tr -d '[:space:]')"
if [[ "$original" == 1 ]]; then printf '\002'; else printf '\001'; fi | dd of="$path" bs=1 seek=64 conv=notrunc status=none
run_case wrong-digest wrong-digest 'WEAVE_INSTALLED_VALIDATION_REFUSED WrongDigest before-execution'
install -m 755 "$backup" "$path"
check_package ci2

# Retain a checked descriptor, replace the installed pathname atomically with
# identical verified bytes, and require the old handle to refuse execution.
setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
  env HOME="$work/home" XDG_CONFIG_HOME="$work/config" WEAVE_SMOKE_ROOT="$work" \
  /fixture/installed-validation-check changed >"$work/changed.log" 2>&1 &
validator=$!
ready=0
for _ in $(seq 1 60); do
  if grep -Fxq 'WEAVE_INSTALLED_VALIDATION_HANDLE_HELD no-execution' "$work/changed.log"; then ready=1; break; fi
  # Parent deliberately has no CAP_KILL after entering this disposable
  # container; kill -0 may report EPERM for the live non-root child.
  sleep .1
done
if [[ "$ready" != 1 ]]; then
  cat "$work/changed.log"
  echo 'WEAVE_INSTALLED_VALIDATION_HANDLE_NOT_READY bounded-marker-wait' >&2
  exit 1
fi
before="$(stat -c '%d:%i' "$path")"
install -m 755 "$backup" "$path.r20-replacement"
mv -T -- "$path.r20-replacement" "$path"
test "$(stat -c '%d:%i' "$path")" != "$before"
check_package ci2
(umask 077; printf 'continue\n' >"$work/installed-handle-continue.tmp")
chown 10001:10001 "$work/installed-handle-continue.tmp"
mv -T "$work/installed-handle-continue.tmp" "$work/installed-handle-continue"
if ! wait "$validator"; then cat "$work/changed.log"; exit 1; fi
validator=''
cat "$work/changed.log"
grep -Fxq 'WEAVE_INSTALLED_VALIDATION_CHANGED_REFUSED same-bytes-new-inode before-execution' "$work/changed.log"
run_case fresh-handle validate "$validated"
run_case lifecycle lifecycle 'WEAVE_INSTALLED_LIFECYCLE_NATIVE_OK exact-saved-profile-switch collision-no-probe own-child-reaped recovery snapshot-unchanged'

# Hold a real installed child with verified local response, replace its fixed
# package pathname with identical verified bytes, then require the common
# lifecycle to refuse further probes and reap exactly that owned child.
setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
  env HOME="$work/home" XDG_CONFIG_HOME="$work/config" WEAVE_SMOKE_ROOT="$work" \
  /fixture/installed-validation-check lifecycle-changed >"$work/lifecycle-changed.log" 2>&1 &
validator=$!
ready=0
for _ in $(seq 1 100); do
  if grep -Fxq 'WEAVE_INSTALLED_LIFECYCLE_HELD verified-owned-child' "$work/lifecycle-changed.log"; then ready=1; break; fi
  sleep .1
done
if [[ "$ready" != 1 ]]; then cat "$work/lifecycle-changed.log"; exit 1; fi
before="$(stat -c '%d:%i' "$path")"
install -m 755 "$backup" "$path.r22-replacement"
mv -T -- "$path.r22-replacement" "$path"
test "$(stat -c '%d:%i' "$path")" != "$before"
check_package ci2
(umask 077; printf 'continue\n' >"$work/installed-lifecycle-continue.tmp")
chown 10001:10001 "$work/installed-lifecycle-continue.tmp"
mv -T "$work/installed-lifecycle-continue.tmp" "$work/installed-lifecycle-continue"
if ! wait "$validator"; then cat "$work/lifecycle-changed.log"; exit 1; fi
validator=''
cat "$work/lifecycle-changed.log"
grep -Fxq 'WEAVE_INSTALLED_LIFECYCLE_CHANGED_REFUSED no-additional-local-request exact-owned-child-retired listener-closed' "$work/lifecycle-changed.log"
run_case lifecycle-fresh lifecycle 'WEAVE_INSTALLED_LIFECYCLE_NATIVE_OK exact-saved-profile-switch collision-no-probe own-child-reaped recovery snapshot-unchanged'
for receipt in lifecycle lifecycle-fresh; do
  grep -Fxq 'WEAVE_INSTALLED_SEALED_CONFIG_ADVERSE_OK write-resize-reseal-refused no-path-fallback source-drift-refused' "$work/$receipt.log"
  grep -Fxq 'WEAVE_INSTALLED_SEALED_CONFIG_COMMAND phase=validate exact-seals-and-bytes' "$work/$receipt.log"
  grep -Fxq 'WEAVE_INSTALLED_SEALED_CONFIG_COMMAND phase=start exact-seals-and-bytes' "$work/$receipt.log"
  grep -Fxq 'WEAVE_INSTALLED_SEALED_CONFIG_NATIVE_OK actual-validate-start-owned-child closed-descriptors' "$work/$receipt.log"
done
run_case parent-death parent-death 'WEAVE_INSTALLED_PARENT_DEATH_NATIVE_GREEN exact-parent-sigkill kernel-child-sigkill subreaper-reaped both-ports-free fixture-workspace-cleaned'
grep -Fxq 'WEAVE_INSTALLED_PARENT_DEATH_PREEXEC_GUARD_OK wrong-parent-refused-before-exec' "$work/parent-death.log"
grep -Fxq 'WEAVE_INSTALLED_PARENT_DEATH_HELD actual-verified-own-child' "$work/parent-death.log"
test ! -e "$work/installed-parent-death-workspace"
test ! -e "$work/installed-parent-death-receipt"
test ! -e "$work/installed-parent-death-permit"
run_case relay relay 'WEAVE_INSTALLED_RELAY_NATIVE_GREEN fixed-loopback-upstream no-direct-fallback wrong-target-refused same-child-recovery all-listeners-closed'
dpkg -r "$pkg"
test ! -e "$path" && test ! -e "$identity"
run_case removed missing 'WEAVE_INSTALLED_VALIDATION_REFUSED Missing before-execution'
test "$(cat "$work/config/sentinel")" = local-installed-validation-preserve-sentinel
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "unexpected retained installed validation child" >&2; exit 1; fi
done
echo WEAVE_INSTALLED_VALIDATION_NATIVE_GREEN actual-installed-typed-validation descriptor-custody adverse-refusal no-retained-core
