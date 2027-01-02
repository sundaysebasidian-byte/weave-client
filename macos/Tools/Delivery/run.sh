#!/bin/bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted && "$(uname -m)" == arm64 && "${GITHUB_REPOSITORY_ID:-}" == 1335945585 ]] || exit 64
test "$#" = 3
out="$1"; old="$2"; new="$3"
test "$old" = "$RUNNER_TEMP/old/Weave.app"
test "$new" = "$RUNNER_TEMP/new/Weave.app"
test -d "$old"; test -d "$new"
test -n "${RELEASE_SHA:-}"
# An exact disposable hosted runner only, and no existing product process,
# library, update cache or non-empty preference domain. Do not modify a
# personal machine, TCC, an existing keychain item, or production state.
python3 - <<'PY_CENSUS'
import os, pathlib, plistlib, subprocess
for name in ("WeaveMac","mihomo","WeaveCoreServiceHost"):
    p=subprocess.run(["pgrep","-x",name],capture_output=True)
    assert p.returncode==1 and not p.stdout
home=pathlib.Path.home()/"Library"
support=home/"Application Support"/"Weave"
cache=home/"Caches"/"io.weave.client.macos"/"update"
assert not support.is_symlink() and (not support.exists() or (support.is_dir() and not any(support.iterdir())))
assert not cache.exists() and not cache.is_symlink()
prefs=subprocess.run(["defaults","export","io.weave.client.macos","-"],capture_output=True)
if prefs.returncode==0:
    assert plistlib.loads(prefs.stdout)=={}
else:
    assert b"does not exist" in prefs.stderr or b"not found" in prefs.stderr
PY_CENSUS
w="$(mktemp -d "$RUNNER_TEMP/weave-ota-053-to-054.XXXXXX")"
tools="$PWD/macos/Tools/Delivery"
export WEAVE_QA_OWNED_APP="$old"
swiftc "$tools/window.swift" -o "$w/window"
swiftc "$tools/owned-ax.swift" -o "$w/owned-ax"
security default-keychain -d user > "$w/default"
security list-keychains -d user > "$w/keychains"
previous=()
while IFS= read -r line; do line="${line#*\"}"; previous+=("${line%\"*}"); done < "$w/keychains"
cleanup() {
  status=$?
  trap - EXIT
  set +e
  "$w/window" quit >/dev/null 2>&1
  sleep 1
  ok=true
  security default-keychain -d user -s "$(tr -d ' "' < "$w/default")" || ok=false
  security list-keychains -d user -s "${previous[@]}" || ok=false
  security delete-keychain "$w/measure.keychain" || ok=false
  [[ "$(security default-keychain -d user)" == "$(cat "$w/default")" ]] || ok=false
  [[ "$(security list-keychains -d user)" == "$(cat "$w/keychains")" ]] || ok=false
  [[ ! -e "$w/measure.keychain" && ! -e "$w/measure.keychain-db" ]] || ok=false
  retired=false
  pgrep -x WeaveMac >/dev/null 2>&1
  [[ "$?" == 1 ]] && retired=true
  printf '{"fixtureKeychainRestored":%s,"ownedAppsRetired":%s}\n' "$ok" "$retired" > "$out/cleanup.json"
  [[ "$ok" == true && "$retired" == true ]] || exit 1
  exit "$status"
}
trap cleanup EXIT
library="$HOME/Library/Application Support/Weave"
mkdir -p "$library"
test ! -f "$library/subscriptions.enc"
key="$(openssl rand -hex 32)"
cat > "$w/seed.swift" <<'SWIFT'
import CryptoKit
import Foundation
let hex = Array(CommandLine.arguments[1].utf8)
let key = Data(stride(from: 0, to: hex.count, by: 2).map { UInt8(String(decoding: hex[$0..<$0 + 2], as: UTF8.self), radix: 16)! })
let nodes = (1...150).map { "  - {name: 'Node \($0)', type: http, server: 127.0.0.1, port: 18999}" }
let id = UUID().uuidString
let library: [[String: Any]] = [["id": id, "name": "Sample", "source": "", "nodeCount": 150, "updatedAt": 0,
                                "payload": "proxies:\n" + nodes.joined(separator: "\n") + "\n"]]
let sealed = try AES.GCM.seal(JSONSerialization.data(withJSONObject: library), using: SymmetricKey(data: key))
try sealed.combined!.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
func rule(_ kind: String, _ value: String, _ exit: String) -> [String: Any] {
    ["id":UUID().uuidString, "kind":kind, "value":value, "exit":[exit: [String:String]()], "enabled":true]
}
let defaults = UserDefaults(suiteName: "io.weave.client.macos")!
let rules = [rule("cidr","203.0.113.77/32","main"), rule("network","tcp","direct"), rule("network","udp","direct")]
defaults.set(try JSONSerialization.data(withJSONObject:["rules":rules]), forKey:"weave.macos.routing.v1")
defaults.set(try JSONSerialization.data(withJSONObject:["subscriptionID":id,"nodeNames":[id:"Node 1"]]), forKey:"weave.macos.connection-selection.v1")
defaults.synchronize()
SWIFT
swift "$w/seed.swift" "$key" "$library/subscriptions.enc"
security create-keychain -p measure "$w/measure.keychain"
security set-keychain-settings "$w/measure.keychain"
security unlock-keychain -p measure "$w/measure.keychain"
security default-keychain -d user -s "$w/measure.keychain"
security list-keychains -d user -s "$w/measure.keychain" "$HOME/Library/Keychains/login.keychain-db"
# Limit the newly generated synthetic item to the two verified original
# signed test executables. No broad ACL, no partition-list or trust override.
security add-generic-password -s io.weave.client.macos -a subscription-master-key-v1 -X "$key" \
  -T "$old/Contents/MacOS/WeaveMac" -T "$new/Contents/MacOS/WeaveMac" "$w/measure.keychain"
defaults write io.weave.client.macos weave.macos.permission-guide -bool true
defaults write io.weave.client.macos weave.macos.connect-at-launch -bool false
defaults write io.weave.client.macos weave.macos.auto-update-app -bool false
defaults write io.weave.client.macos weave.macos.reconnect-on-failure -bool true
defaults write io.weave.client.macos weave.macos.language -string zh-CN
defaults write io.weave.client.macos weave.macos.menu-bar -bool true
sw_vers
sysctl -n hw.model hw.memsize hw.logicalcpu
"$w/window" environment
python3 -u "$tools/ota.py" "$out" "$w" "$old" "$new"
