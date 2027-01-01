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
export XDG_DATA_HOME="$work/data with space"
export XDG_CONFIG_HOME="$work/config"
export XDG_CACHE_HOME="$work/cache"
export GDK_BACKEND=x11
mkdir -m 700 "$XDG_CONFIG_HOME"
printf '%s' 'synthetic config retained' >"$XDG_CONFIG_HOME/fixture"
installer=linux/ui/install-local.py
binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
desktop="$XDG_DATA_HOME/applications/io.weave.client.linux.prototype.desktop"
installed="$XDG_DATA_HOME/weave-linux-prototype/weave-linux-desktop"

python3 "$installer" status | grep -Fx 'Not installed'
test ! -e "$XDG_DATA_HOME"
mkdir -m 700 "$XDG_CONFIG_HOME/weave-linux-prototype"
(umask 077; printf '%s\n' 'dark=true' 'reduced_motion=true' >"$XDG_CONFIG_HOME/weave-linux-prototype/preferences")
cp -- "$XDG_CONFIG_HOME/weave-linux-prototype/preferences" "$work/preferences.before"
if [[ -n "${WEAVE_PREVIOUS_BINARY:-}" ]]; then
  test -x "$WEAVE_PREVIOUS_BINARY"
  if cmp -s "$WEAVE_PREVIOUS_BINARY" "$binary"; then echo "previous and current must be distinct builds" >&2; exit 1; fi
  python3 "$installer" install "$WEAVE_PREVIOUS_BINARY"
  cmp "$WEAVE_PREVIOUS_BINARY" "$installed"
  desktop-file-validate "$desktop"
fi
python3 "$installer" install "$binary"
cmp "$work/preferences.before" "$XDG_CONFIG_HOME/weave-linux-prototype/preferences"
if [[ -n "${WEAVE_PREVIOUS_BINARY:-}" ]]; then echo "WEAVE_DEVELOPMENT_UPGRADE_OK distinct-prior-current retained-appearance"; fi
test -x "$installed"
cmp "$binary" "$installed"
desktop-file-validate "$desktop"
python3 "$installer" status | grep -Fx Installed
python3 "$installer" install "$binary"
desktop-file-validate "$desktop"
gio launch "$desktop"
ready=0
for _ in $(seq 1 100); do
  mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$' || true)
  if [[ "${#windows[@]}" == 1 ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
pid="$(xdotool getwindowpid "${windows[0]}")"
test "$(readlink -f "/proc/$pid/exe")" = "$installed"
echo "WEAVE_INSTALLED_DESKTOP_LAUNCH_OK"
kill "$pid"
for _ in $(seq 1 50); do
  if [[ "$(readlink -f "/proc/$pid/exe" 2>/dev/null || true)" != "$installed" ]]; then break; fi
  sleep 0.1
done
test "$(readlink -f "/proc/$pid/exe" 2>/dev/null || true)" != "$installed"
pid=''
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
test "$(cat "$XDG_CONFIG_HOME/fixture")" = 'synthetic config retained'
cmp "$work/preferences.before" "$XDG_CONFIG_HOME/weave-linux-prototype/preferences"
python3 "$installer" status | grep -Fx 'Not installed'
python3 "$installer" install "$binary"
cmp "$binary" "$installed"
python3 "$installer" uninstall
mkdir -m 700 "$work/unrelated"
printf '%s' 'unrelated fixture' >"$work/unrelated/sentinel"
ln -s "$work/unrelated" "$work/linked-data"
if XDG_DATA_HOME="$work/linked-data" python3 "$installer" install "$binary"; then echo "must refuse symbolic data root" >&2; exit 1; fi
test "$(cat "$work/unrelated/sentinel")" = 'unrelated fixture'
echo "WEAVE_LOCAL_INSTALL_OK install reinstall launch preserve-changed refuse-overwrite uninstall keep-config refuse-symlink"
