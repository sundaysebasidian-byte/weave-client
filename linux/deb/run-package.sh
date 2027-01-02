#!/usr/bin/env bash
set -Eeuo pipefail
trap 'printf "WEAVE_DEB_ASSERT_FAILED line=%s command=%s\\n" "$LINENO" "$BASH_COMMAND" >&2' ERR

if [[ "${1:-}" == user ]]; then
  phase="${2:?}"
  test "$(id -u)" = 10001
  test "$(cat "$WEAVE_SMOKE_ROOT/test-only")" = WEAVE_LINUX_SYNTHETIC_TEST_ONLY
  test "$XDG_CONFIG_HOME" = "$WEAVE_SMOKE_ROOT/config"
  test "$HOME" = "$WEAVE_SMOKE_ROOT/home"
  export GDK_BACKEND=x11 GSK_RENDERER=cairo
  app=''
  own=false
  cleanup_user() {
    if [[ -n "$app" && -e "/proc/$app/exe" ]] && [[ "$(readlink "/proc/$app/exe" 2>/dev/null || true)" == /usr/bin/weave-linux-desktop ]]; then
      kill "$app" 2>/dev/null || true
      if [[ "$own" == true ]]; then wait "$app" 2>/dev/null || true; fi
    fi
  }
  trap cleanup_user EXIT
  window() { xdotool search --onlyvisible --name '^Weave Linux$'; }
  wait_window() {
    local windows
    for _ in $(seq 1 200); do
      windows="$(window 2>/dev/null || true)"
      if [[ -n "$windows" && "$windows" != *$'\n'* ]]; then printf '%s\n' "$windows"; return 0; fi
      sleep 0.05
    done
    return 1
  }
  live() {
    [[ -r "/proc/$1/stat" ]] && [[ "$(awk '{print $3}' "/proc/$1/stat" 2>/dev/null || true)" != Z ]]
  }
  stop_owned() {
    local mode="$1" wid
    if live "$app"; then
      test "$(readlink "/proc/$app/exe")" = /usr/bin/weave-linux-desktop
      if [[ "$mode" == keyboard ]]; then
        wid="$(wait_window)"
        xdotool windowfocus "$wid"
        xdotool key --clearmodifiers ctrl+q
      else
        kill "$app"
      fi
      for _ in $(seq 1 100); do
        if ! live "$app"; then break; fi
        sleep 0.05
      done
    fi
    ! live "$app"
    closed=0
    for _ in $(seq 1 100); do
      if ! window >/dev/null 2>&1; then closed=1; break; fi
      sleep 0.05
    done
    test "$closed" = 1
    if [[ "$own" == true ]]; then wait "$app" 2>/dev/null || true; fi
    app=''
    own=false
  }
  if [[ "$phase" == old ]]; then
    # The independently accepted old binary creates actual synthetic app data.
    WEAVE_UI_SMOKE=wide /usr/bin/weave-linux-desktop >"$WEAVE_SMOKE_ROOT/old-smoke.log" 2>&1 &
    app=$!; own=true
    ready=0
    for _ in $(seq 1 150); do
      if grep -Fq WEAVE_UI_SMOKE_OK "$WEAVE_SMOKE_ROOT/old-smoke.log"; then ready=1; break; fi
      if ! live "$app"; then break; fi
      sleep 0.1
    done
    cat "$WEAVE_SMOKE_ROOT/old-smoke.log"
    test "$ready" = 1
    stop_owned term
    echo WEAVE_DEB_OLD_SYNTHETIC_STATE_CREATED
  fi
  # An actual freedesktop launcher, not a direct-exec substitute.
  t0="$(date +%s%N)"
  gio launch /usr/share/applications/io.weave.client.linux.prototype.desktop
  wid="$(wait_window)"
  t1="$(date +%s%N)"
  app="$(xdotool getwindowpid "$wid")"
  test "$(readlink "/proc/$app/exe")" = /usr/bin/weave-linux-desktop
  test "$(awk '/^Uid:/{print $3}' "/proc/$app/status")" = 10001
  echo "WEAVE_DEB_NATIVE_LAUNCH phase=$phase launcher=GIO uid=10001 visible_ms=$(((t1-t0)/1000000))"
  import -window "$wid" "$WEAVE_SMOKE_ROOT/package-$phase.png"
  convert "$WEAVE_SMOKE_ROOT/package-$phase.png" -strip -quality 78 "$WEAVE_SMOKE_ROOT/package-$phase.jpg"
  echo "WEAVE_DEB_SCREEN_$phase dimensions=$(identify -format '%wx%h' "$WEAVE_SMOKE_ROOT/package-$phase.png")"
  sha256sum "$WEAVE_SMOKE_ROOT/package-$phase.jpg"
  echo "WEAVE_DEB_SCREEN_${phase}_BEGIN"
  base64 -w 120 "$WEAVE_SMOKE_ROOT/package-$phase.jpg"
  echo "WEAVE_DEB_SCREEN_${phase}_END"
  if [[ "$phase" == new ]]; then stop_owned keyboard; else stop_owned term; fi
  # Direct native process for a same-renderer, same-display resource sample.
  # It is the installed binary and still runs unprivileged.
  for trial in 1 2 3; do
    t0="$(date +%s%N)"
    /usr/bin/weave-linux-desktop &
    app=$!; own=true
    wid="$(wait_window)"
    t1="$(date +%s%N)"
    test "$(xdotool getwindowpid "$wid")" = "$app"
    sleep 0.3
    read -r pss rss < <(awk '/^Pss:/{p=$2} /^Rss:/{r=$2} END{print p,r}' "/proc/$app/smaps_rollup")
    a="$(awk '{print $14+$15}' "/proc/$app/stat")"
    sleep 2
    b="$(awk '{print $14+$15}' "/proc/$app/stat")"
    echo "WEAVE_DEB_RESOURCE phase=$phase trial=$trial visible_ms=$(((t1-t0)/1000000)) pss_kb=$pss rss_kb=$rss idle_ticks_2s=$((b-a))"
    if [[ "$phase" == new ]]; then stop_owned keyboard; else stop_owned term; fi
  done
  exit
fi

# Root is confined to this ephemeral, network-none package manager container.
test "$(id -u)" = 0
test "$(ls -1 /sys/class/net)" = lo
printf "%s\n" WEAVE_DEB_RUNTIME_DOC_POLICY
grep -hE "^path-(exclude|include)[= ]/usr/share/doc/" /etc/dpkg/dpkg.cfg.d/* || true
test -f /fixture/previous.deb && test -f /fixture/current.deb
test ! -e /usr/bin/weave-linux-desktop
pkg=weave-linux-prototype
app_id=io.weave.client.linux.prototype
doc="/usr/share/doc/$pkg"
identity="/usr/share/$pkg/BUILD-ID"
work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
trap 'rm -rf -- "$work"' EXIT
mkdir -m 700 "$work/home" "$work/config" "$work/cache" "$work/data" "$work/runtime"
(umask 077; printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$work/test-only")
chown -R 10001:10001 "$work"
for deb in /fixture/previous.deb /fixture/current.deb; do
  test "$(dpkg-deb -f "$deb" Package)" = "$pkg"
  test "$(dpkg-deb -f "$deb" Architecture)" = "$(dpkg --print-architecture)"
  control="$(dpkg-deb --ctrl-tarfile "$deb" | tar -tf -)"
  test "$(printf '%s\n' "$control" | grep -cE '^\./(control|md5sums)$')" = 2
  if printf '%s\n' "$control" | grep -Eq '(postinst|preinst|prerm|postrm|conffiles)'; then exit 1; fi
  content="$(dpkg-deb --fsys-tarfile "$deb" | tar -tf -)"
  if printf '%s\n' "$content" | grep -Eq '^\./(etc/|lib/systemd/|usr/lib/systemd/)|mihomo|\.service$'; then exit 1; fi
done
version() { dpkg-query -W -f '${Version}' "$pkg"; }
verify_package() {
  local deb="$1"
  test -x /usr/bin/weave-linux-desktop
  echo "WEAVE_DEB_VERIFY version=$(version) executable=$(stat -c '%a %s' /usr/bin/weave-linux-desktop)"
  (cd /; md5sum --check "/var/lib/dpkg/info/$pkg.md5sums")
  if ! verification="$(dpkg --verify "$pkg")"; then
    printf 'WEAVE_DEB_DPKG_VERIFY_FAILED %s\n' "$verification" >&2
    return 1
  fi
  printf 'WEAVE_DEB_DPKG_VERIFY [%s]\n' "$verification"
  test -z "$verification"
  desktop-file-validate "/usr/share/applications/$app_id.desktop"
  appstreamcli validate --no-net "/usr/share/metainfo/$app_id.metainfo.xml"
  test -f "/usr/share/icons/hicolor/scalable/apps/$app_id.svg"
  test -f "$doc/copyright"
  grep -Fq "GNU GENERAL PUBLIC LICENSE" "$doc/copyright"
  expected="$(sed -n 's/^binary_sha256=//p' "$identity")"
  test "$(sha256sum /usr/bin/weave-linux-desktop | awk '{print $1}')" = "$expected"
  cmp <(dpkg-deb --fsys-tarfile "$deb" | tar -xOf - "./usr/share/$pkg/BUILD-ID") "$identity"
  test "$(sed -n 's/^architecture=//p' "$identity")" = "$(dpkg --print-architecture)"
  [[ "$(sed -n 's/^source=//p' "$identity")" =~ ^[a-f0-9]{40}$ ]]
  [[ "$(sed -n 's/^packaging_source=//p' "$identity")" =~ ^[a-f0-9]{40}$ ]]
  [[ "$(sed -n 's/^source_date_epoch=//p' "$identity")" =~ ^[0-9]+$ ]]
  cat "$identity"
}
run_user() {
  setpriv --reuid=10001 --regid=10001 --clear-groups --no-new-privs \
    env HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_DATA_HOME="$work/data" XDG_CACHE_HOME="$work/cache" XDG_RUNTIME_DIR="$work/runtime" WEAVE_SMOKE_ROOT="$work" \
    dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' bash /fixture/run-package.sh user "$1"
}
dpkg -i /fixture/previous.deb
echo "WEAVE_DEB_INSTALLED_OLD version=$(version)"
test "$(version)" = '0.1.0~ci1'
verify_package /fixture/previous.deb
old_source="$(sed -n 's/^source=//p' "$identity")"
old_packaging_source="$(sed -n 's/^packaging_source=//p' "$identity")"
old_sha="$(sha256sum /usr/bin/weave-linux-desktop | awk '{print $1}')"
run_user old
prefs="$work/config/weave-linux-prototype/preferences"
catalog="$work/config/weave-linux-prototype/catalog-data/catalog"
test -f "$prefs" && test -f "$catalog"
sha256sum "$prefs" "$catalog" >"$work/private-before.sha256"
dpkg -i /fixture/current.deb
echo "WEAVE_DEB_INSTALLED_NEW version=$(version)"
test "$(version)" = '0.1.0~ci2'
verify_package /fixture/current.deb
new_sha="$(sha256sum /usr/bin/weave-linux-desktop | awk '{print $1}')"
test "$new_sha" != "$old_sha"
test "$(sed -n 's/^source=//p' "$identity")" != "$old_source"
test "$(sed -n 's/^packaging_source=//p' "$identity")" = "$old_packaging_source"
test "$(sed -n 's/^source=//p' "$identity")" = "$old_packaging_source"
echo WEAVE_DEB_INSTALLED_PROVENANCE_OK distinct-binary-sources exact-shared-packaging-source
sha256sum --check "$work/private-before.sha256"
run_user new
sha256sum --check "$work/private-before.sha256"
echo WEAVE_DEB_DISTINCT_UPGRADE_OK native-package-old-to-new preserved-local-data
dpkg --remove "$pkg"
dpkg --purge "$pkg"
test ! -e /usr/bin/weave-linux-desktop
test ! -e "/usr/share/applications/$app_id.desktop"
test ! -e "/usr/share/icons/hicolor/scalable/apps/$app_id.svg"
test ! -e "/usr/share/metainfo/$app_id.metainfo.xml"
test ! -e "$identity"
sha256sum --check "$work/private-before.sha256"
echo WEAVE_DEB_UNINSTALL_OK package-owned-files-removed local-data-preserved
