#!/bin/bash
# Runs only on a disposable GitHub runner: it installs and removes a root service.
set -uo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Disposable CI runner only'; exit 64; }
src="$(cd "$(dirname "$0")" && pwd)"; core="$src/../../macos/Resources/mihomo"
w="$(mktemp -d)"; cd "$w"
say() { printf '\n### %s\n' "$*"; }
code() { curl -s -o /dev/null -m "${2:-12}" -w '%{http_code}' "$1"; true; }
dst=/Library/PrivilegedHelperTools/io.weave.probe; ld=/Library/LaunchDaemons

say system; sw_vers; spctl --status; id -un; date -u

say "self-signed identity (free, no Apple account)"
cat > c.cnf <<'C'
[req]
distinguished_name=d
x509_extensions=e
prompt=no
[d]
CN=Weave Probe Self Signed
[e]
basicConstraints=critical,CA:false
keyUsage=critical,digitalSignature
extendedKeyUsage=critical,codeSigning
C
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -keyout k.pem -out c.pem -config c.cnf 2>/dev/null
openssl pkcs12 -export -legacy -inkey k.pem -in c.pem -out i.p12 -passout pass:probe 2>/dev/null || openssl pkcs12 -export -inkey k.pem -in c.pem -out i.p12 -passout pass:probe
security create-keychain -p probe probe.keychain; security set-keychain-settings probe.keychain; security unlock-keychain -p probe probe.keychain
security list-keychains -d user -s probe.keychain login.keychain; security default-keychain -s probe.keychain
security import i.p12 -k probe.keychain -P probe -T /usr/bin/codesign >/dev/null; security set-key-partition-list -S apple-tool:,apple: -s -k probe probe.keychain >/dev/null
h="$(openssl x509 -in c.pem -outform der | shasum | cut -d' ' -f1 | tr a-f A-F)"
req() { echo "identifier \"$1\" and certificate leaf = H\"$h\""; }

say "build"
swiftc -parse-as-library "$src/shared.swift" "$src/daemon.swift" -o daemon || exit 1
swiftc -parse-as-library "$src/shared.swift" "$src/version.swift" "$src/client.swift" -o v1 || exit 1
sed 's/v1/v2/' "$src/version.swift" > version.swift; swiftc -parse-as-library "$src/shared.swift" version.swift "$src/client.swift" -o v2 || exit 1
cp v1 adhoc1; cp v2 adhoc2; cp v1 impostor
codesign -f -s "$h" -i io.weave.probe.service daemon; codesign -f -s "$h" -i io.weave.probe.client v1; codesign -f -s "$h" -i io.weave.probe.client v2
codesign -f -s - -i io.weave.probe.client impostor; codesign -f -s - -i io.weave.probe.adhoc adhoc1; codesign -f -s - -i io.weave.probe.adhoc adhoc2
codesign --verify --strict -R "=$(req io.weave.probe.client)" v2 && echo 'pinned self-signed requirement: valid across versions'

say "SMAppService (Apple's in-app service installer)"
for kind in adhoc self; do
  b="$w/$kind.app/Contents"; mkdir -p "$b/MacOS" "$b/Library/LaunchDaemons"; cp v1 "$b/MacOS/Probe"; cp daemon "$b/MacOS/daemon"
  /usr/libexec/PlistBuddy -c "Add :CFBundleIdentifier string io.weave.probe.$kind" -c 'Add :CFBundleExecutable string Probe' -c 'Add :CFBundlePackageType string APPL' "$b/Info.plist" >/dev/null
  /usr/libexec/PlistBuddy -c 'Add :Label string io.weave.probe.sm' -c 'Add :BundleProgram string Contents/MacOS/daemon' "$b/Library/LaunchDaemons/io.weave.probe.sm.plist" >/dev/null
  id=-; [[ $kind == self ]] && id="$h"; codesign -f -s "$id" "$b/MacOS/daemon"; codesign -f -s "$id" "$w/$kind.app"
  echo "[$kind]"; perl -e 'alarm 20; exec @ARGV' "$b/MacOS/Probe" register
  xattr -w com.apple.quarantine '0081;00000000;Safari;' "$w/$kind.app"; spctl -a -vv "$w/$kind.app" 2>&1
done

say "Keychain access after an app update"
./adhoc1 kcadd probe-adhoc; echo -n 'ad-hoc same version '; ./adhoc1 kcget probe-adhoc; echo -n 'ad-hoc next version '; ./adhoc2 kcget probe-adhoc
./v1 kcadd probe-self; echo -n 'self-signed same version '; ./v1 kcget probe-self; echo -n 'self-signed next version '; ./v2 kcget probe-self

say "install through the macOS administrator prompt path (osascript)"
pw="Pb$(openssl rand -hex 12)"; sudo sysadminctl -addUser wvprobe -password "$pw" -admin 2>&1 | tail -1
cat > service.plist <<P
<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>Label</key><string>io.weave.probe.service</string>
<key>ProgramArguments</key><array><string>$dst/daemon</string><string>$(req io.weave.probe.client)</string></array>
<key>MachServices</key><dict><key>io.weave.probe.service</key><true/></dict><key>RunAtLoad</key><true/></dict></plist>
P
cat > core.plist <<P
<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>Label</key><string>io.weave.probe.core</string>
<key>ProgramArguments</key><array><string>$dst/mihomo</string><string>-d</string><string>$dst</string></array>
<key>StandardOutPath</key><string>/var/log/weave-probe.log</string></dict></plist>
P
cp "$core" mihomo; codesign -f -s "$h" -i io.weave.probe.mihomo mihomo; cp "$src/config.yaml" .
cat > install.sh <<I
set -e
install -d -o root -g wheel -m 755 "$dst"
install -o root -g wheel -m 755 "$w/daemon" "$w/mihomo" "$dst/"
install -o root -g wheel -m 600 "$w/config.yaml" "$dst/"
for n in service core; do install -o root -g wheel -m 644 "$w/\$n.plist" "$ld/io.weave.probe.\$n.plist"; launchctl bootstrap system "$ld/io.weave.probe.\$n.plist"; done
echo "installed as uid \$(id -u)"
I
chmod -R a+rX "$w"; for p in "$(dirname "$w")"; do ls -ld "$p"; done
if ! perl -e 'alarm 60; exec @ARGV' osascript -e "do shell script \"/bin/bash '$w/install.sh' 2>&1\" user name \"wvprobe\" password \"$pw\" with administrator privileges"; then
  echo 'osascript path failed; falling back to sudo'; sudo bash "$w/install.sh"
fi
ls -lO "$dst" 2>&1; sleep 2

say "app <-> root service authentication without Developer ID"
echo -n 'genuine app:   '; ./v1 xpc "$(req io.weave.probe.service)"
echo -n 'updated app:   '; ./v2 xpc "$(req io.weave.probe.service)"
echo -n 'impostor app:  '; ./impostor xpc "$(req io.weave.probe.service)"

say "network before TUN"
route -n get 1.1.1.1 | grep interface; echo "example.com $(code https://example.com) example.org $(code https://example.org)"

say "diagnose forwarding: one change at a time"
gw="$(route -n get default | awk '/gateway/{print $2}')"; nic="$(route -n get default | awk '/interface/{print $2}')"
echo "uplink $nic gateway $gw"; netstat -rnf inet | grep '^default'
variant() {
  local name="$1" edit="$2" hook="${3:-true}"
  sed -E "$edit" "$w/config.yaml" > "$w/diag.yaml"
  sudo install -o root -g wheel -m 600 "$w/diag.yaml" "$dst/config.yaml"; sudo rm -f /var/log/weave-probe.log
  sudo launchctl kickstart system/io.weave.probe.core; sleep 3; eval "$hook"
  echo "[$name] by-ip $(code https://1.1.1.1/cdn-cgi/trace 8) by-name $(code https://example.com 8) rejected-rule $(code https://example.org 5) unreachable-lines $(grep -c 'network is unreachable' /var/log/weave-probe.log)"
  echo "[$name] scoped lookup on $nic: $(route -n get -ifscope "$nic" 1.1.1.1 2>&1 | awk '/interface|gateway/{printf "%s %s; ",$1,$2}')"
  grep -E 'level=(warning|error)' /var/log/weave-probe.log | sed -E 's/^time="[^"]*" //' | cut -c1-160 | sort | uniq -c | sort -rn | head -3
  sudo launchctl kill TERM system/io.weave.probe.core; sleep 2
}
variant baseline 's/^x$//'
netstat -rnf inet | grep '^default'
variant no-strict-route 's/strict-route: true/strict-route: false/'
variant default-routes '/route-(exclude-)?address:/d'
variant fixed-interface "s/auto-detect-interface: true/auto-detect-interface: false/; s/^mode: rule/mode: rule\\
interface-name: $nic/"
variant scoped-default 's/^x$//' "sudo route -n add -ifscope $nic default $gw"
sudo route -n delete -ifscope "$nic" default >/dev/null 2>&1
variant defaults-only '/route-(exclude-)?address:/d; s/strict-route: true/strict-route: false/; /mtu:/d; s/stack: mixed/stack: gvisor/'
sudo install -o root -g wheel -m 600 "$w/config.yaml" "$dst/config.yaml"

for round in 1 2 3; do
  say "TUN round $round"
  t0=$(python3 -c 'import time;print(time.time())')
  sudo launchctl kickstart system/io.weave.probe.core
  for _ in $(seq 60); do netstat -rnf inet | grep -q 'utun4242' && break; sleep 0.25; done
  python3 -c "import time;print('utun ready in %.2fs'%(time.time()-$t0))"; sleep 1
  ps -axo user,comm | grep "[i]o.weave.probe/mihomo"
  ifconfig utun4242 | head -4; route -n get 1.1.1.1 | grep interface
  echo "IPv6 halves on utun: $(netstat -rnf inet6 | grep -c utun4242)"
  echo "example.com $(code https://example.com) (expect 200); example.org $(code https://example.org 6) (expect 000, rejected by the rule); direct to IP $(code https://1.1.1.1/cdn-cgi/trace)"
  dscacheutil -q host -a name example.com | grep ip_address | head -2
  if [[ $round == 3 ]]; then sudo pkill -9 -f io.weave.probe/mihomo; echo 'killed with SIGKILL'; else sudo launchctl kill TERM system/io.weave.probe.core; fi
  sleep 2; ifconfig utun4242 >/dev/null 2>&1 && echo 'LEFTOVER utun' || echo 'utun gone'
  echo "leftover routes: $(netstat -rn | grep -c utun4242)"; sudo dscacheutil -flushcache; sudo killall -HUP mDNSResponder
  route -n get 1.1.1.1 | grep interface; echo "after stop: example.com $(code https://example.com) example.org $(code https://example.org)"
done
grep -E 'example\.(com|org)' /var/log/weave-probe.log | cut -c1-230 | head -6; grep -iE 'level=(error|fatal)' /var/log/weave-probe.log | cut -c1-230 | head

say uninstall
for n in service core; do sudo launchctl bootout "system/io.weave.probe.$n"; sudo rm -f "$ld/io.weave.probe.$n.plist"; done
sudo rm -rf "$dst"; sudo sysadminctl -deleteUser wvprobe 2>&1 | tail -1
sudo launchctl list | grep -c io.weave.probe; ls "$ld" /Library/PrivilegedHelperTools | grep -c io.weave.probe
echo "final: example.com $(code https://example.com)"; echo DONE
