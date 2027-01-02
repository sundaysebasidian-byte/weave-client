#!/usr/bin/env bash
set -euo pipefail
work="$(mktemp -d)"
pid=''
cleanup() {
  if [[ -n "$pid" ]] && [[ "$(readlink -f "/proc/$pid/exe" 2>/dev/null || true)" == "$XDG_DATA_HOME/weave-linux-prototype/weave-linux-desktop" ]]; then
    kill "$pid" 2>/dev/null || true
  fi
  rm -rf -- "$work"
}
trap cleanup EXIT
# Exercise literal UTF-8 plus ordinary spaces in the real installed path.
# Do not change the real user/session locale outside this test process.
export LC_ALL=C.UTF-8
export XDG_DATA_HOME="$work/数据 é 路径 with space"
export XDG_CONFIG_HOME="$work/config"
export XDG_CACHE_HOME="$work/cache"
export GDK_BACKEND=x11
mkdir -m 700 "$XDG_CONFIG_HOME"
printf '%s' 'synthetic config retained' >"$XDG_CONFIG_HOME/fixture"
installer="${WEAVE_CURRENT_INSTALLER:-linux/ui/install-local.py}"
python3 -I -B linux/ui/test-install-transaction.py
binary="$(realpath "${WEAVE_CURRENT_BINARY:-linux/ui/target/debug/weave-linux-desktop}")"
desktop="$XDG_DATA_HOME/applications/io.weave.client.linux.prototype.desktop"
installed="$XDG_DATA_HOME/weave-linux-prototype/weave-linux-desktop"
previous="$XDG_DATA_HOME/weave-linux-prototype/previous-install.bin"

python3 "$installer" status | grep -Fx 'Not installed'
test ! -e "$XDG_DATA_HOME"
# Wrong architecture and malformed input refuse before any installer writes.
python3 - "$binary" "$work/wrong-architecture.elf" <<'PY'
import os,struct,sys
from pathlib import Path
with open(sys.argv[1],"rb") as f: header=bytearray(f.read(64))
assert len(header)==64 and header[:7]==b"\x7fELF\x02\x01\x01"
struct.pack_into("<H",header,18,183 if os.uname().machine=="x86_64" else 62)
Path(sys.argv[2]).write_bytes(header)
PY
printf '\177ELF' >"$work/malformed.elf"
if python3 "$installer" install "$work/wrong-architecture.elf" 2>"$work/wrong-architecture.log"; then exit 1; fi
grep -F 'architecture does not match' "$work/wrong-architecture.log"
if python3 "$installer" install "$work/malformed.elf"; then exit 1; fi
test ! -e "$XDG_DATA_HOME"
echo WEAVE_LOCAL_INSTALL_ELF_PREFLIGHT_GREEN wrong-architecture-malformed-before-any-install-state

mkdir -m 700 "$XDG_CONFIG_HOME/weave-linux-prototype"
(umask 077; printf '%s\n' 'dark=true' 'reduced_motion=true' >"$XDG_CONFIG_HOME/weave-linux-prototype/preferences")
cp -- "$XDG_CONFIG_HOME/weave-linux-prototype/preferences" "$work/preferences.before"
catalog="$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data/catalog"
templates="$XDG_CONFIG_HOME/weave-linux-prototype/template-data/templates"
mkdir -m 700 "$(dirname "$catalog")" "$(dirname "$templates")"
(umask 077; printf 'WEAVE_LOCAL_CATALOG_V1\n1001\n1000\tsynthetic local label\n' >"$catalog"; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42431\n' >"$templates")
config_before="$(sha256sum "$catalog" "$templates" "$XDG_CONFIG_HOME/weave-linux-prototype/preferences" "$XDG_CONFIG_HOME/fixture")"
check_config() { test "$(sha256sum "$catalog" "$templates" "$XDG_CONFIG_HOME/weave-linux-prototype/preferences" "$XDG_CONFIG_HOME/fixture")" = "$config_before"; }
launch_and_close() {
  local expected="$1" ready=0
  cmp "$expected" "$installed"
  gio launch "$desktop"
  for _ in $(seq 1 100); do
    mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$' || true)
    if [[ "${#windows[@]}" == 1 ]]; then ready=1; break; fi
    sleep 0.1
  done
  test "$ready" = 1
  pid="$(xdotool getwindowpid "${windows[0]}")"
  test "$(readlink -f "/proc/$pid/exe")" = "$installed"
  cmp "$expected" "/proc/$pid/exe"
  xdotool windowfocus "${windows[0]}"
  xdotool key --clearmodifiers ctrl+q
  for _ in $(seq 1 100); do
    if [[ "$(readlink -f "/proc/$pid/exe" 2>/dev/null || true)" != "$installed" ]]; then break; fi
    sleep 0.1
  done
  test "$(readlink -f "/proc/$pid/exe" 2>/dev/null || true)" != "$installed"
  pid=''
  check_config
}
if [[ -n "${WEAVE_PREVIOUS_BINARY:-}" ]]; then
  test -x "$WEAVE_PREVIOUS_BINARY"
  if cmp -s "$WEAVE_PREVIOUS_BINARY" "$binary"; then echo "previous and current must be distinct builds" >&2; exit 1; fi
  python3 "$installer" install "$WEAVE_PREVIOUS_BINARY"
  cmp "$WEAVE_PREVIOUS_BINARY" "$installed"
  desktop-file-validate "$desktop"
  test ! -e "$previous"
  launch_and_close "$WEAVE_PREVIOUS_BINARY"
fi
python3 "$installer" install "$binary"
cmp "$work/preferences.before" "$XDG_CONFIG_HOME/weave-linux-prototype/preferences"
if [[ -n "${WEAVE_PREVIOUS_BINARY:-}" ]]; then echo "WEAVE_DEVELOPMENT_UPGRADE_OK distinct-prior-current retained-appearance"; fi
test -x "$installed"
cmp "$binary" "$installed"
desktop-file-validate "$desktop"
python3 "$installer" status | grep -Fx Installed
if [[ -n "${WEAVE_PREVIOUS_BINARY:-}" ]]; then
  test "$(stat -c %a "$previous")" = 600
  previous_before="$(sha256sum "$previous")"
  previous_inode="$(stat -c %i "$previous")"
fi
python3 "$installer" install "$binary"
desktop-file-validate "$desktop"
launch_and_close "$binary"
echo "WEAVE_INSTALLED_DESKTOP_LAUNCH_OK"
if [[ -n "${WEAVE_PREVIOUS_BINARY:-}" ]]; then
  test "$(sha256sum "$previous")" = "$previous_before"
  test "$(stat -c %i "$previous")" = "$previous_inode"
  review="$(python3 "$installer" review-rollback)"
  printf '%s\n' "$review"
  current_pin="$(printf '%s\n' "$review" | sed -n 's/^Current receipt SHA256: //p')"
  previous_pin="$(printf '%s\n' "$review" | sed -n 's/^Previous snapshot SHA256: //p')"
  test "$current_pin" = "$(sha256sum "$XDG_DATA_HOME/weave-linux-prototype/receipt.json" | cut -d ' ' -f1)"
  test "$previous_pin" = "$(sha256sum "$previous" | cut -d ' ' -f1)"
  test "$(printf '%s\n' "$review" | sed -n 's/^Previous binary SHA256: //p')" = "$(sha256sum "$WEAVE_PREVIOUS_BINARY" | cut -d ' ' -f1)"
  if python3 "$installer" rollback --current-receipt "$current_pin" --previous-snapshot "$(printf '%064d' 0)"; then exit 1; fi
  cmp "$binary" "$installed"
  test "$(sha256sum "$previous")" = "$previous_before"
  # A changed private snapshot must refuse review/rollback/update/uninstall.
  cp -- "$previous" "$work/original-previous.bin"
  printf 'synthetic trailing corruption' >>"$previous"
  corrupt="$(sha256sum "$previous")"
  if python3 "$installer" review-rollback; then exit 1; fi
  if python3 "$installer" rollback --current-receipt "$current_pin" --previous-snapshot "$previous_pin"; then exit 1; fi
  if python3 "$installer" install "$binary"; then exit 1; fi
  if python3 "$installer" uninstall; then exit 1; fi
  test "$(sha256sum "$previous")" = "$corrupt"
  cmp "$binary" "$installed"
  check_config
  cp -- "$work/original-previous.bin" "$previous"
  python3 "$installer" rollback --current-receipt "$current_pin" --previous-snapshot "$previous_pin"
  cmp "$WEAVE_PREVIOUS_BINARY" "$installed"
  desktop-file-validate "$desktop"
  launch_and_close "$WEAVE_PREVIOUS_BINARY"
  review="$(python3 "$installer" review-rollback)"
  reverse_current="$(printf '%s\n' "$review" | sed -n 's/^Current receipt SHA256: //p')"
  reverse_previous="$(printf '%s\n' "$review" | sed -n 's/^Previous snapshot SHA256: //p')"
  test "$(printf '%s\n' "$review" | sed -n 's/^Previous binary SHA256: //p')" = "$(sha256sum "$binary" | cut -d ' ' -f1)"
  if python3 "$installer" rollback --current-receipt "$current_pin" --previous-snapshot "$previous_pin"; then exit 1; fi
  cmp "$WEAVE_PREVIOUS_BINARY" "$installed"
  python3 "$installer" rollback --current-receipt "$reverse_current" --previous-snapshot "$reverse_previous"
  launch_and_close "$binary"
  test "$(stat -c %a "$previous")" = 600
  echo WEAVE_LOCAL_INSTALL_ROLLBACK_NATIVE_GREEN actual-prior-launch distinct-upgrade-current-launch review-refusal-tamper reversible-prior-launch-forward-launch exact-config
else
  test ! -e "$previous"
  if python3 "$installer" review-rollback; then exit 1; fi
fi
cp -- "$desktop" "$work/original.desktop"
printf '%s\n' '# synthetic edit' >> "$desktop"
if python3 "$installer" uninstall; then echo "must refuse changed launcher" >&2; exit 1; fi
test -x "$installed"
grep -Fq 'synthetic edit' "$desktop"
if python3 "$installer" install "$binary"; then echo "must refuse changed launcher on install" >&2; exit 1; fi
cp -- "$work/original.desktop" "$desktop"
cp -- "$installed" "$work/original-elf"
printf '%s' 'synthetic changed binary' >>"$installed"
if python3 "$installer" uninstall; then echo "must refuse modified binary" >&2; exit 1; fi
if python3 "$installer" install "$binary"; then echo "must refuse overwriting modified binary" >&2; exit 1; fi
cp -- "$work/original-elf" "$installed"
python3 "$installer" uninstall
test ! -e "$desktop"
test ! -e "$installed"
test ! -e "$previous"
check_config
test "$(cat "$XDG_CONFIG_HOME/fixture")" = 'synthetic config retained'
cmp "$work/preferences.before" "$XDG_CONFIG_HOME/weave-linux-prototype/preferences"
python3 "$installer" status | grep -Fx 'Not installed'
python3 "$installer" install "$binary"
cmp "$binary" "$installed"
python3 "$installer" uninstall
test ! -e "$previous"
check_config
mkdir -m 700 "$work/unrelated"
printf '%s' 'unrelated fixture' >"$work/unrelated/sentinel"
ln -s "$work/unrelated" "$work/linked-data"
if XDG_DATA_HOME="$work/linked-data" python3 "$installer" install "$binary"; then echo "must refuse symbolic data root" >&2; exit 1; fi
test "$(cat "$work/unrelated/sentinel")" = 'unrelated fixture'
echo "WEAVE_LOCAL_INSTALL_OK install reinstall launch preserve-changed refuse-overwrite uninstall keep-config refuse-symlink"
