#!/bin/bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted && "$(uname -m)" == arm64 && "${GITHUB_REPOSITORY_ID:-}" == 1335945585 ]] || exit 64
out="$1"; old="$2"
w="$(mktemp -d "$RUNNER_TEMP/paired.XXXXXX")"
tools="$PWD/macos/Tools/Comparison"
if [[ -n "${3:-}" ]]; then
  new=("$3")
else
  bash macos/build-trial.sh "$w/new"
  new=("$w"/new/package.*/Weave.app)
fi
clang -Wall -Werror -O2 "$tools/usage.c" -o "$w/usage"
swiftc "$tools/window.swift" -o "$w/window"
if [[ -z "${3:-}" || ( -n "${RELEASE_SHA:-}" && "${OTA_ONLY:-0}" != 1 ) ]]; then
  swift build --package-path macos -c release --product WeaveServiceProbe
  probe="$(swift build --package-path macos -c release --show-bin-path)/WeaveServiceProbe"
  if [[ -n "${3:-}" ]]; then
    # Read-only preflight of the fixture's two historical helper commands.
    # No root script execution until both original public bundle pins pass.
    for app in "$old" "${new[0]}"; do
      "$probe" comparison-install "$app" b084291fcb0cb32612587dae7c7f4e21b7aef099 > "$w/installation-script-check"
      test -s "$w/installation-script-check"
    done
    "$probe" comparison-remove > "$w/removal-script-check"
    test -s "$w/removal-script-check"
  fi
fi
security default-keychain -d user > "$w/default"
security list-keychains -d user > "$w/keychains"
previous=()
while IFS= read -r line; do line="${line#*\"}"; previous+=("${line%\"*}"); done < "$w/keychains"
# Same disposable official host, restore only this fixture's resources and
# retain a terminal truth receipt even when a measurement fails.
test -z "$(pgrep -x WeaveMac || true)"
baseline_route="$(route -n get 203.0.113.77 | awk '/interface:/{print $2}')"
baseline_proxy="$(scutil --proxy)"
mkdir -p "$out"
cleanup() {
  status=$?
  trap - EXIT
  set +e
  "$w/window" quit
  sleep 1
  ok=true
  if [[ -f "$w/installed" ]]; then "$probe" comparison-remove | sudo /bin/sh || ok=false; fi
  security default-keychain -d user -s "$(tr -d ' "' < "$w/default")" || ok=false
  security list-keychains -d user -s "${previous[@]}" || ok=false
  security delete-keychain "$w/measure.keychain" || ok=false
  [[ "$(security default-keychain -d user)" == "$(cat "$w/default")" ]] || ok=false
  [[ "$(security list-keychains -d user)" == "$(cat "$w/keychains")" ]] || ok=false
  [[ ! -e "$w/measure.keychain" && ! -e "$w/measure.keychain-db" ]] || ok=false
  retired=false
  [[ -z "$(pgrep -x WeaveMac || true)" && -z "$(pgrep -x mihomo || true)" && -z "$(pgrep -x WeaveCoreServiceHost || true)" ]] && retired=true
  network=false
  [[ "$(route -n get 203.0.113.77 | awk '/interface:/{print $2}')" == "$baseline_route" && "$(scutil --proxy)" == "$baseline_proxy" ]] && network=true
  printf '{"fixtureKeychainRestored":%s,"ownedAppsRetired":%s,"networkRestored":%s}\n' "$ok" "$retired" "$network" > "$out/cleanup.json"
  [[ "$ok" == true && "$retired" == true && "$network" == true ]] || exit 1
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
let rules = [rule("cidr","203.0.113.77/32","main"), rule("suffix","example.com","main"), rule("network","tcp","direct"), rule("network","udp","direct")]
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
security add-generic-password -A -s io.weave.client.macos -a subscription-master-key-v1 -X "$key" "$w/measure.keychain"
partitions=apple-tool:,apple:
for item in "$old" "${new[0]}"; do
  hash="$(codesign -dvvv "${item#*=}" 2>&1 | sed -n 's/^CDHash=//p')"
  partitions+=",cdhash:$hash"
done
security set-generic-password-partition-list -S "$partitions" -s io.weave.client.macos -a subscription-master-key-v1 -k measure "$w/measure.keychain" >/dev/null
defaults write io.weave.client.macos weave.macos.permission-guide -bool true
defaults write io.weave.client.macos weave.macos.connect-at-launch -bool true
defaults write io.weave.client.macos weave.macos.auto-update-app -bool false
defaults write io.weave.client.macos weave.macos.reconnect-on-failure -bool true
defaults write io.weave.client.macos weave.macos.language -string zh-CN
defaults write io.weave.client.macos weave.macos.menu-bar -bool true
if [[ -z "${3:-}" ]]; then
  # Record the actual shared runner preference; never change it.
  "$w/window" environment
fi
sw_vers
sysctl -n hw.model hw.memsize hw.logicalcpu
if [[ "${ORIGINAL_UI:-}" == 1 ]]; then
  python3 -u "$tools/compare.py" "$out" "$w" "$w/unused" "$old" "$old"
  exit
fi
if [[ -n "${3:-}" ]]; then
  test -n "${RELEASE_SHA:-}"
  # Both production bundles share the same observed host accessibility preference.
  "$w/window" environment
  # Keep independent signed-package acceptance available if the previous
  # client's install UI is unavailable, without silently installing anything.
  if [[ "${SUSTAINED:-0}" == 1 ]]; then
    python3 -u "$tools/compare.py" "$out" "$w" "$probe" "$old" "${new[0]}"
    exit 0
  fi
  if [[ "${OTA_ONLY:-0}" == 1 ]]; then
    python3 -u "$tools/ota.py" "$out" "$w" "$old" "${new[0]}"
    exit 0
  fi
  status=0
  python3 -u "$tools/ota.py" "$out" "$w" "$old" "${new[0]}" || status=$?
  "$w/window" quit || true
  for i in {1..60}; do pgrep -x WeaveMac >/dev/null || break; sleep .25; done
  if pgrep -x WeaveMac >/dev/null; then exit 3; fi
  defaults write io.weave.client.macos weave.macos.auto-update-app -bool false
  defaults write io.weave.client.macos weave.macos.connect-at-launch -bool true
  python3 -u "$tools/compare.py" "$out" "$w" "$probe" "$old" "${new[0]}"
  exit "$status"
fi
python3 -u "$tools/compare.py" "$out" "$w" "$probe" "$old" "${new[0]}"
