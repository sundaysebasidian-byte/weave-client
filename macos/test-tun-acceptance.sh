#!/bin/bash
# Installs the real root service, runs TUN through it and removes it again. It changes system
# routing and DNS, so it only runs on a disposable GitHub runner.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$(id -u)" != 0 ]] || { echo 'Disposable CI runner only'; exit 64; }
root="$(cd "$(dirname "$0")/.." && pwd)"
evidence="${1:?usage: test-tun-acceptance.sh EVIDENCE_DIRECTORY}"
mkdir -p "$evidence"
w="$(mktemp -d /tmp/weave-acceptance.XXXXXX)"
chmod 755 "$w"
label=io.weave.client.macos.core-service
host_dir=/Library/PrivilegedHelperTools/io.weave.client.macos.host
store=/Library/PrivilegedHelperTools/io.weave.client.macos
plist=/Library/LaunchDaemons/$label.plist
anchor=com.apple/000.io.weave.client
admin=weaveaccept
admin_password="Wa$(openssl rand -hex 16)"
upstream=''
holder=''
passed=0

say() { printf '\n### %s\n' "$*"; }
pass() { passed=$((passed + 1)); echo "PASS $*"; }
fail() { echo "FAIL $*"; diagnose; exit 1; }
check() { local name="$1"; shift; if "$@"; then pass "$name"; else fail "$name"; fi; }
diagnose() {
  set +e
  echo '--- diagnostics'
  launchctl print "system/$label" 2>&1 | head -40
  ls -leOd / /Library /Library/PrivilegedHelperTools "$host_dir" "$store" 2>&1
  sudo ls -lR "$store" 2>&1 | head -40
  networksetup -listallnetworkservices
  netstat -rn | head -60
  sudo pfctl -a "$anchor" -sr 2>&1
  sudo pfctl -a "$anchor" -F rules 2>/dev/null
  echo '--- last routes and interfaces seen while the core was starting'
  cat "$w/starting.txt" 2>/dev/null
  sudo log show --last 5m --style compact --predicate 'process == "WeaveCoreServiceHost" OR eventMessage CONTAINS "io.weave.client"' 2>/dev/null | tail -40
  cat "$w"/hold*.log
  tail -30 "$w/upstream.log"
}
cleanup() {
  set +e
  # First, so a failed round never leaves the runner cut off.
  sudo pfctl -a "$anchor" -F rules >/dev/null 2>&1
  [[ -n "$holder" ]] && kill "$holder" 2>/dev/null
  [[ -n "$upstream" ]] && sudo pkill -f "mihomo -d $w/upstream"
  if [[ -f "$plist" ]]; then sudo launchctl bootout "system/$label"; sudo rm -f "$plist"; fi
  sudo rm -rf "$host_dir" "$store"
  sudo sysadminctl -deleteUser "$admin" >/dev/null 2>&1
  cp "$w"/*.log "$evidence/" 2>/dev/null
}
trap cleanup EXIT

say 'self-signed code signing identities'
security create-keychain -p acceptance "$w/signing.keychain"
security set-keychain-settings "$w/signing.keychain"
security unlock-keychain -p acceptance "$w/signing.keychain"
security list-keychains -d user -s "$w/signing.keychain" login.keychain
identity() {
  cat > "$w/$1.cnf" <<CNF
[req]
distinguished_name=d
x509_extensions=e
prompt=no
[d]
CN=$1
[e]
basicConstraints=critical,CA:false
keyUsage=critical,digitalSignature
extendedKeyUsage=critical,codeSigning
CNF
  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -keyout "$w/$1.key" -out "$w/$1.pem" -config "$w/$1.cnf" 2>/dev/null
  openssl pkcs12 -export -legacy -inkey "$w/$1.key" -in "$w/$1.pem" -out "$w/$1.p12" -passout pass:acceptance 2>/dev/null ||
    openssl pkcs12 -export -inkey "$w/$1.key" -in "$w/$1.pem" -out "$w/$1.p12" -passout pass:acceptance
  security import "$w/$1.p12" -k "$w/signing.keychain" -P acceptance -T /usr/bin/codesign >/dev/null
  openssl x509 -in "$w/$1.pem" -outform der | shasum | cut -d' ' -f1 | tr a-f A-F
}
signer="$(identity Weave-Acceptance)"
stranger="$(identity Somebody-Else)"
security set-key-partition-list -S apple-tool:,apple: -s -k acceptance "$w/signing.keychain" >/dev/null

say 'build the app and its stand-in with that identity'
WEAVE_MAC_SIGN_IDENTITY="$signer" WEAVE_MAC_OUTPUT_ROOT="$w/out" bash "$root/macos/build-app.sh"
app="$(echo "$w"/out/package.*/Weave.app)"
chmod -R a+rX "$w/out"
swift build --package-path "$root/macos" --configuration release --product WeaveServiceProbe
built="$(swift build --package-path "$root/macos" --configuration release --show-bin-path)/WeaveServiceProbe"
probe="$w/probe"; adhoc="$w/probe-adhoc"; other="$w/probe-other"
cp "$built" "$probe"; cp "$built" "$adhoc"; cp "$built" "$other"
codesign -f --options runtime -s "$signer" -i io.weave.client.macos "$probe"
codesign -f -s - -i io.weave.client.macos "$adhoc"
codesign -f --options runtime -s "$stranger" -i io.weave.client.macos "$other"

say 'install through the administrator prompt path'
sudo sysadminctl -addUser "$admin" -password "$admin_password" -admin >/dev/null 2>&1
as_admin() { perl -e 'alarm 120; exec @ARGV' osascript -e "do shell script $1 user name \"$admin\" password \"$admin_password\" with administrator privileges"; }
check 'status before install' test "$("$probe" status "$app")" = notInstalled
as_admin "$("$probe" install-script "$app")"
check 'status after install' test "$("$probe" status "$app")" = enabled
check 'a fresh service is not reported as switched off' test "$("$probe" blocked-by-system)" = false
check 'installed copy belongs to root' test -z "$(find "$host_dir" ! -user root)"
check 'installed copy is not writable by others' test -z "$(find "$host_dir" -perm +022)"
for _ in $(seq 100); do pgrep -u root -f "$host_dir/Weave.app/Contents/MacOS/WeaveCoreServiceHost" >/dev/null && break; sleep 0.2; done
check 'host runs as root' pgrep -u root -f "$host_dir/Weave.app/Contents/MacOS/WeaveCoreServiceHost"

say 'who may talk to the service'
check 'the signed app is accepted' grep -q 'state' <<<"$("$probe" connect)"
check 'unchecked client with the right signer is accepted (control)' test "$("$probe" raw)" = accepted
check 'ad-hoc impostor is refused' test "$("$adhoc" raw)" = refused
check 'other certificate with the same identifier is refused' test "$("$other" raw)" = refused
hardened() { grep -q 'flags=.*runtime' <<<"$(codesign -dv "$1" 2>&1)"; }
check 'the app is signed with the hardened runtime' hardened "$app"
check 'the service host is signed with the hardened runtime' hardened "$app/Contents/MacOS/WeaveCoreServiceHost"
# The hardened runtime keeps injected libraries out only while System Integrity Protection is on,
# as it is on a normal Mac. Hosted runners have it off.
sip="$(csrutil status 2>&1)"; echo "$sip"
if [[ "$sip" == *'status: enabled'* ]]; then
cat > "$w/inject.c" <<'C'
#include <stdio.h>
#include <stdlib.h>
__attribute__((constructor)) static void injected(void) {
    const char *path = getenv("WEAVE_INJECTED");
    FILE *file = path ? fopen(path, "w") : NULL;
    if (file) fclose(file);
}
C
clang -dynamiclib "$w/inject.c" -o "$w/inject.dylib"
codesign -f -s - "$w/inject.dylib"
DYLD_INSERT_LIBRARIES="$w/inject.dylib" WEAVE_INJECTED="$w/control-marker" "$adhoc" raw >/dev/null
check 'library injection works on an unprotected binary (control)' test -e "$w/control-marker"
DYLD_INSERT_LIBRARIES="$w/inject.dylib" WEAVE_INJECTED="$w/marker" "$probe" raw >/dev/null
check 'library injection is ignored by the signed app' test ! -e "$w/marker"
else
  echo 'SKIPPED library injection test: System Integrity Protection is off on this machine'
fi

say 'a changed source bundle is not installed'
cp -R "$app" "$w/tampered.app"
echo changed >> "$w/tampered.app/Contents/Resources/LICENSE"
installed_before="$(shasum -a 256 "$host_dir/Weave.app/Contents/_CodeSignature/CodeResources")"
if as_admin "$("$probe" install-script "$w/tampered.app")"; then fail 'tampered bundle was installed'; fi
check 'previous installation survives a refused one' test "$installed_before" = "$(shasum -a 256 "$host_dir/Weave.app/Contents/_CodeSignature/CodeResources")"
check 'no staging copy is left' test ! -e "$host_dir.new"

say 'a test node: an HTTP proxy that leaves through the physical interface'
uplink="$(route -n get default | awk '/interface:/{print $2}')"
gateway="$(route -n get default | awk '/gateway:/{print $2}')"
mkdir "$w/upstream"
cat > "$w/upstream/config.yaml" <<YAML
mixed-port: 18080
interface-name: $uplink
log-level: info
mode: rule
ipv6: false
dns:
  enable: true
  ipv6: false
  nameserver: ['https://1.1.1.1/dns-query', 'https://8.8.8.8/dns-query']
rules:
  - DOMAIN,example.org,REJECT
  - MATCH,DIRECT
YAML
sudo "$root/macos/Resources/mihomo" -d "$w/upstream" -f "$w/upstream/config.yaml" > "$w/upstream.log" 2>&1 &
upstream=$!
echo 'proxies: [{name: acceptance, type: http, server: 127.0.0.1, port: 18080}]' > "$w/provider.yaml"

code() { curl -s -o /dev/null -m "${2:-12}" -w '%{http_code}' "$1" || true; }
# The network service that carries the default route.
service="$(networksetup -listnetworkserviceorder | grep -B1 "Device: $uplink)" | head -1 | sed 's/^([0-9*]*) //')"
dns() { networksetup -getdnsservers "$service"; }
tunnel() { route -n get 1.1.1.1 | awk '/interface:/{print $2}'; }
flush() { sudo dscacheutil -flushcache; sudo killall -HUP mDNSResponder; sleep 1; }
until_true() { for _ in $(seq 100); do if "$@"; then return 0; fi; sleep 0.2; done; return 1; }
restored() { [[ "$(dns)" == "$before" && "$(tunnel)" == "$uplink" ]]; }
before="$(dns)"
echo "uplink $uplink, service '$service', DNS before: $before"
check 'network before TUN' test "$(code https://example.com)" = 200

rounds=0
connect_tun() {
  rounds=$((rounds + 1))
  control="$w/control$rounds"; mkdir "$control"
  log="$w/hold$rounds.log"
  "$probe" hold "$w/provider.yaml" acceptance "$control" "$@" > "$log" 2>&1 &
  holder=$!
  for _ in $(seq 100); do
    grep -q '^start ' "$log" && break
    tables="$(netstat -rn -f inet; netstat -rn -f inet6)"
    if grep -q utun <<<"$tables"; then
      { echo "$tables"; ifconfig | grep -A6 '^utun'; sudo cat "$store"/runtime/*/config.yaml 2>/dev/null | sed -n '/^tun:/,/^dns:/p'; } > "$w/starting.txt" || true
    fi
    sleep 0.3
  done
  grep -q '^start ' "$log" || fail 'no reply to start'
  cat "$log"
  check "round $rounds: core reports running" grep -q '^start state(.*running' "$log"
}

say 'round 1: traffic, DNS and a normal stop'
connect_tun
check 'default traffic goes into a utun' grep -q '^utun' <<<"$(tunnel)"
device="$(tunnel)"
check 'IPv6 is routed into the same utun' grep -q "$device" <<<"$(netstat -rn -f inet6)"
check 'system DNS points at the resolver' test "$(dns)" = 223.5.5.5
check 'the LAN gateway stays off the tunnel' test "$(route -n get "$gateway" | awk '/interface:/{print $2}')" = "$uplink"
flush
check 'system names resolve through the core' grep -q '198\.18\.' <<<"$(dscacheutil -q host -a name example.com)"
check 'HTTPS works through TUN' test "$(code https://example.com)" = 200
check 'the request went through the node' grep -q 'example\.com:443' "$w/upstream.log"
check 'the node rule applies' test "$(code https://example.org 6)" = 000
check 'direct-to-IP traffic works' grep -q '^[23]' <<<"$(code https://1.1.1.1/cdn-cgi/trace)"
touch "$control/stop"; wait "$holder"; holder=''
cat "$log"
check 'stop is confirmed' grep -q '^stop state(.*stopped' "$log"
check 'DNS and routes are restored' until_true restored
check "the utun is gone" bash -c "! ifconfig $device >/dev/null 2>&1"
flush
check 'network after stop' test "$(code https://example.org)" = 200

say 'round 2: the app is killed, and a DNS server set by the person comes back'
sudo networksetup -setdnsservers "$service" 8.8.8.8
before="$(dns)"
connect_tun
check 'system DNS points at the resolver' test "$(dns)" = 223.5.5.5
kill -9 "$holder"; wait "$holder" 2>/dev/null || true; holder=''
check 'DNS and routes are restored after the app died' until_true restored
sudo networksetup -setdnsservers "$service" Empty
before="$(dns)"

say 'round 3: the core is killed'
connect_tun
sudo pkill -9 -f "$store/versions/.*/Contents/Resources/mihomo"
check 'DNS and routes are restored after the core died' until_true restored
# The network is back before the service has finished cleaning up, and until then it answers "stopping".
reports_failed() { touch "$control/query"; sleep 0.5; grep -q '^status state(.*failed' "$log"; }
check 'the app is told the core failed' until_true reports_failed
touch "$control/stop"; wait "$holder"; holder=''

say 'round 4: the service itself is killed'
connect_tun
sudo pkill -9 -f "$host_dir/Weave.app/Contents/MacOS/WeaveCoreServiceHost"
check 'its core dies with it' until_true bash -c "! pgrep -f '$store/versions/.*/Contents/Resources/mihomo' >/dev/null"
kill "$holder" 2>/dev/null || true; wait "$holder" 2>/dev/null || true; holder=''
flush
echo "DNS while the service is down: $(dns)"
check 'names still resolve with the resolver left in place' test "$(code https://example.com)" = 200
"$probe" connect
check 'the next connection starts the service, which restores DNS' until_true restored

blocked() { [[ "$(code https://1.1.1.1/cdn-cgi/trace 4)" == 000 ]]; }
open_again() { [[ "$(code https://example.com)" == 200 ]]; }
rules() { sudo pfctl -a "$anchor" -sr 2>/dev/null; }

say 'changes reach a running session, with a fixed port and a network kept off the tunnel'
connect_tun port=17899 exclude=1.0.0.0/24,2606:4700:4700::1001/128
device="$(tunnel)"
core_id="$(pgrep -f "$store/versions/.*/Contents/Resources/mihomo")"
way() { route -n get "$@" | awk '/interface:/{print $2}'; }
check 'default traffic goes into a utun' grep -q '^utun' <<<"$device"
check 'the excluded network stays on the uplink' test "$(way 1.0.0.1)" = "$uplink"
check 'its neighbours do not' test "$(way 1.0.1.1)" = "$device"
check 'the excluded IPv6 address is not routed into the tunnel' test "$(way -inet6 2606:4700:4700::1001 2>/dev/null)" != "$device"
check 'its IPv6 neighbours are' test "$(way -inet6 2606:4700:4700::1111)" = "$device"
check 'an excluded address is reached directly' grep -q '^[23]' <<<"$(code https://1.0.0.1/cdn-cgi/trace)"
check 'the fixed port accepts proxy requests' test "$(curl -s -o /dev/null -m 12 -x http://127.0.0.1:17899 -w '%{http_code}' https://example.com || true)" = 200
flush
check 'the second site works before the change' test "$(code https://example.net)" = 200
python3 - "$w/held" <<'PY' &
import http.client, os, sys, time
connection = http.client.HTTPSConnection('example.com', timeout=20)
connection.request('GET', '/')
connection.getresponse().read()
open(sys.argv[1] + '.open', 'w').close()
connection.auto_open = 0
while not os.path.exists(sys.argv[1] + '.again'):
    time.sleep(0.1)
connection.request('GET', '/')
sys.exit(0 if connection.getresponse().status == 200 else 1)
PY
held=$!
check 'a connection is open' until_true test -e "$w/held.open"
printf example.net > "$control/reload"
check 'the running core takes the change' until_true grep -q '^reload state(.*running' "$log"
check 'readings for a hidden window arrive' until_true grep -q '^snapshot received' "$log"
check 'the new rule applies' test "$(code https://example.net 6)" = 000
check 'other traffic goes on' test "$(code https://example.com)" = 200
touch "$w/held.again"
check 'the connection opened before the change is still usable' wait "$held"
check 'it is the same core' test "$(pgrep -f "$store/versions/.*/Contents/Resources/mihomo")" = "$core_id"
check 'the tunnel and the exclusion stay' test "$(tunnel) $(way 1.0.0.1)" = "$device $uplink"
check 'system DNS still points at the resolver' test "$(dns)" = 223.5.5.5
touch "$control/stop"; wait "$holder"; holder=''
cat "$log"
check 'DNS and routes are restored' until_true restored

say 'kill switch: nothing leaves outside the tunnel, and a dead core leaves the block in place'
connect_tun guard exclude=1.0.0.0/24
check 'traffic still works through the tunnel' open_again
check 'an excluded network is let through' grep -q '^[23]' <<<"$(code https://1.0.0.1/cdn-cgi/trace)"
check 'the block is loaded' grep -q 'block drop out quick all' <<<"$(rules)"
check 'a program bound to the uplink is refused' test "$(curl -s -o /dev/null -m 4 --interface "$uplink" -w '%{http_code}' https://1.1.1.1/cdn-cgi/trace || true)" = 000
sudo pkill -9 -f "$store/versions/.*/Contents/Resources/mihomo"
check 'DNS and routes are restored' until_true restored
flush
check 'nothing leaves after the core died' blocked
check 'the service says it is blocking' grep -q 'blocking(true)' <<<"$("$probe" blocking)"
"$probe" unblock
check 'unblocking brings the network back' until_true open_again
check 'the anchor is empty again' test -z "$(rules | grep block)"
touch "$control/stop"; wait "$holder"; holder=''

say 'kill switch: a stop and a killed service keep the block until it is lifted'
connect_tun guard
touch "$control/stop"; wait "$holder"; holder=''
check 'a stop alone does not lift the block' blocked
"$probe" unblock
check 'the network is back after unblocking' until_true open_again
connect_tun guard
sudo pkill -9 -f "$host_dir/Weave.app/Contents/MacOS/WeaveCoreServiceHost"
kill "$holder" 2>/dev/null || true; wait "$holder" 2>/dev/null || true; holder=''
check 'the block outlives the service' blocked
check 'the next service knows about it' grep -q 'blocking(true)' <<<"$("$probe" blocking)"
"$probe" unblock
check 'the network is back' until_true open_again

say 'update in place while connected and guarded'
connect_tun guard
as_admin "$("$probe" install-script "$app")"
check 'reinstall leaves DNS and routes restored' until_true restored
kill "$holder" 2>/dev/null || true; wait "$holder" 2>/dev/null || true; holder=''
check 'status after reinstall' test "$("$probe" status "$app")" = enabled
check 'reinstalling lifts the block' until_true open_again

say 'uninstall while connected and guarded'
connect_tun guard
as_admin "$("$probe" uninstall-script)"
check 'DNS and routes are restored by uninstall' until_true restored
kill "$holder" 2>/dev/null || true; wait "$holder" 2>/dev/null || true; holder=''
check 'no launch daemon is left' test ! -e "$plist"
check 'no installed files are left' test ! -e "$host_dir" -a ! -e "$store"
check 'launchd forgot the service' bash -c "! launchctl print system/$label >/dev/null 2>&1"
check 'status after uninstall' test "$("$probe" status "$app")" = notInstalled
check 'network after uninstall' test "$(code https://example.com)" = 200
check 'no block is left' test -z "$(rules | grep block)"

say "all $passed checks passed"
