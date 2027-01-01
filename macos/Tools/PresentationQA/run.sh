#!/bin/bash
# Disposable public-repository QA runner only. Exact admitted old and candidate
# bundles, original user signing identity untouched, synthetic data/keychain only.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted && "$(uname -m)" == arm64 && "${GITHUB_REPOSITORY_ID:-}" == 1335945585 && "${GITHUB_REF:-}" == refs/heads/qa/macos-044-resource-r6-0101 ]] || exit 64
out="$1"; old="$2"; new="$3"
test "$old" = "$RUNNER_TEMP/old/Weave.app"
test "$new" = "$RUNNER_TEMP/new/Weave.app"
test -z "$(pgrep -x WeaveMac || true)"
test -z "$(pgrep -x mihomo || true)"
test -z "$(pgrep -x WeaveCoreServiceHost || true)"
w="$(mktemp -d "$RUNNER_TEMP/resource.XXXXXX")"
tools="$PWD/macos/Tools/PresentationQA"
mkdir -p "$out"
clang -Wall -Werror -O2 "$tools/usage.c" -o "$w/usage"
clang -Wall -Werror -O2 "$tools/bound-option.c" -o "$w/bound-option"
swiftc "$tools/owned-ui.swift" -o "$w/owned-ui"
swiftc "$tools/network-state.swift" -o "$w/network-state"
swiftc -parse-as-library "$tools/analyze-frames.swift" -o "$w/analyze-frames"
swiftc -parse-as-library "$tools/public-native.swift" -o "$w/public-native"
export QA_IP_BOUND_IF="$("$w/bound-option")"
test "$QA_IP_BOUND_IF" -gt 0
export QA_PRIMARY_IFACE="$(route -n get 203.0.113.77 | awk '/interface:/{print $2}')"
[[ -n "$QA_PRIMARY_IFACE" && "$QA_PRIMARY_IFACE" != utun* ]]
# Fixed public DNS identity before any proxy/TUN capture; do not permit arbitrary egress.
# macOS /bin/bash 3.2 cannot parse this heredoc inside process
# substitution. Use an ordinary owned file, then read the two exact values.
python3 - "$w/public-pins" <<'PY'
import socket,ipaddress,sys
from pathlib import Path
def clean(name):
 a=sorted({v[4][0] for v in socket.getaddrinfo(name,443,socket.AF_INET) if ipaddress.ip_address(v[4][0]).is_global})
 assert a
 return a[0]
p,g=clean("example.com"),clean("www.gstatic.com")
assert p!=g
Path(sys.argv[1]).write_text(p+" "+g+"\n")
PY
read -r QA_PUBLIC_IP QA_GSTATIC_IP < "$w/public-pins"
export QA_PUBLIC_IP QA_GSTATIC_IP
codesign --verify --deep --strict -R '=identifier "io.weave.client.macos" and certificate leaf = H"B084291FCB0CB32612587DAE7C7F4E21B7AEF099"' "$old"
codesign --verify --deep --strict "$new"
codesign -d --extract-certificates="$w/trial-leaf" "$new"
export QA_TRIAL_LEAF="$(shasum "$w/trial-leaf0" | cut -d' ' -f1)"
test "${#QA_TRIAL_LEAF}" = 40
test "$(openssl x509 -inform der -in "$w/trial-leaf0" -noout -subject -nameopt RFC2253)" = 'subject=CN=Weave trial build'
test "$QA_TRIAL_LEAF" != b084291fcb0cb32612587dae7c7f4e21b7aef099
codesign --verify --deep --strict -R "=identifier \"io.weave.client.macos\" and certificate leaf = H\"$QA_TRIAL_LEAF\"" "$new"
swift build --package-path macos -c release --product WeaveServiceProbe
probe="$(swift build --package-path macos -c release --show-bin-path)/WeaveServiceProbe"
"$probe" comparison-install "$old" b084291fcb0cb32612587dae7c7f4e21b7aef099 > "$w/old-script-check"
"$probe" comparison-install "$new" "$QA_TRIAL_LEAF" > "$w/new-script-check"
"$probe" comparison-remove > "$w/remove-script-check"
test -s "$w/old-script-check" && test -s "$w/new-script-check" && test -s "$w/remove-script-check"
# Actual full baseline before changing any test resources.
python3 - "$w" "$out" <<'PY'
import json,subprocess,hashlib,sys
from pathlib import Path
w,out=map(Path,sys.argv[1:])
raw=subprocess.check_output(["scutil","--proxy"],text=True).strip()
typed=json.loads(subprocess.check_output([w/"network-state"],text=True))
b={"typed":typed,"scutilSHA256":hashlib.sha256(raw.encode()).hexdigest()}
for p in [w,out]:(p/"baseline-network.json").write_text(json.dumps(b,sort_keys=True)+"\n")
PY
security default-keychain -d user > "$w/default"
security list-keychains -d user > "$w/keychains"
previous=()
while IFS= read -r line; do line="${line#*\"}"; previous+=("${line%\"*}"); done < "$w/keychains"
cleanup() {
  status=$?
  trap - EXIT
  set +e
  pid="$(pgrep -x WeaveMac || true)"
  if [[ -n "$pid" && "$pid" != *$'\n'* ]]; then
    # Exact existing native helper checks bundle path and single PID. Only
    # the same task-owned process is eligible; never use kill or user input.
    "$w/owned-ui" "$pid" "$old" quit || "$w/owned-ui" "$pid" "$new" quit
    for i in $(seq 1 20); do kill -0 "$pid" 2>/dev/null || break; sleep .5; done
    if kill -0 "$pid" 2>/dev/null; then
      "$w/owned-ui" "$pid" "$old" menu-quit || "$w/owned-ui" "$pid" "$new" menu-quit
      for i in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep .5; done
    fi
  fi
  service=true
  if [[ -f "$w/installed" ]]; then "$probe" comparison-remove | sudo /bin/sh || service=false; fi
  keychain=true
  security default-keychain -d user -s "$(tr -d ' \"' < "$w/default")" || keychain=false
  security list-keychains -d user -s "${previous[@]}" || keychain=false
  if [[ -e "$w/measure.keychain" || -e "$w/measure.keychain-db" ]]; then security delete-keychain "$w/measure.keychain" || keychain=false; fi
  [[ "$(security default-keychain -d user)" == "$(cat "$w/default")" ]] || keychain=false
  [[ "$(security list-keychains -d user)" == "$(cat "$w/keychains")" ]] || keychain=false
  rm -f "$w/task-seed.key"
  retired=false
  [[ -z "$(pgrep -x WeaveMac || true)" && -z "$(pgrep -x mihomo || true)" && -z "$(pgrep -x WeaveCoreServiceHost || true)" ]] && retired=true
  python3 - "$w" "$out" "$service" "$keychain" "$retired" <<'PY'
import json,subprocess,hashlib,sys
from pathlib import Path
w,out=map(Path,sys.argv[1:3])
b=json.loads((w/"baseline-network.json").read_text())
raw=subprocess.check_output(["scutil","--proxy"],text=True).strip()
typed=json.loads(subprocess.check_output([w/"network-state"],text=True))
a={"typed":typed,"scutilSHA256":hashlib.sha256(raw.encode()).hexdigest()}
r=dict(serviceRetired=sys.argv[3]=="true",fixtureKeychainRestored=sys.argv[4]=="true",ownedAppsRetired=sys.argv[5]=="true",networkTypedRestored=a["typed"]==b["typed"],rawScutilDigestEqual=a["scutilSHA256"]==b["scutilSHA256"],before=b,after=a)
(out/"cleanup.json").write_text(json.dumps(r,sort_keys=True)+"\n")
assert all(r[k] for k in ["serviceRetired","fixtureKeychainRestored","ownedAppsRetired","networkTypedRestored","rawScutilDigestEqual"])
PY
  rc=$?
  [[ "$rc" == 0 ]] || exit 1
  exit "$status"
}
trap cleanup EXIT
library="$HOME/Library/Application Support/Weave"
mkdir -p "$library"
test ! -e "$library/subscriptions.enc"
test ! -e "$library/traffic.json"
key="$(openssl rand -hex 32)"
printf "%s" "$key" > "$w/task-seed.key"
chmod 600 "$w/task-seed.key"
cat > "$w/seed.swift" <<'SWIFT'
import CryptoKit
import Foundation
let hex = Array(CommandLine.arguments[1].utf8)
let key = Data(stride(from: 0, to: hex.count, by: 2).map { UInt8(String(decoding: hex[$0..<$0 + 2], as: UTF8.self), radix: 16)! })
let stress = ProcessInfo.processInfo.environment["QA_STRESS"] == "1"
let id = UUID().uuidString
let library: [[String: Any]] = (0...(stress ? 3 : 0)).map { index in
    let count = !stress ? 150 : index == 0 ? 1000 : 500
    let nodes = (1...count).map { "  - {name: 'Node \($0)', type: http, server: 127.0.0.1, port: 18999}" }
    return ["id": index == 0 ? id : UUID().uuidString, "name": index == 0 ? "Sample" : "Sample \(index + 1)",
            "source": "", "nodeCount": count, "updatedAt": 0, "payload": "proxies:\n" + nodes.joined(separator: "\n") + "\n"]
}
let sealed = try AES.GCM.seal(JSONSerialization.data(withJSONObject: library), using: SymmetricKey(data: key))
try sealed.combined!.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
func rule(_ kind: String, _ value: String, _ exit: String) -> [String: Any] {
    ["id":UUID().uuidString, "kind":kind, "value":value, "exit":[exit: [String:String]()], "enabled":true]
}
let defaults = UserDefaults(suiteName: "io.weave.client.macos")!
var rules = [rule("cidr","203.0.113.77/32","main"), rule("cidr", ProcessInfo.processInfo.environment["QA_PUBLIC_IP"]! + "/32", "main"), rule("suffix","example.com","main")]
var appRules: [[String: Any]] = []
if stress {
    // Real icons from the disposable runner's installed system apps only.
    let names = try FileManager.default.contentsOfDirectory(atPath: "/System/Applications")
        .filter { $0.hasSuffix(".app") }.sorted().prefix(32)
    appRules = names.map { name in
        ["path": "/System/Applications/" + name, "name": String(name.dropLast(4)),
         "exit": ["direct": [String:String]()]]
    }
    precondition(appRules.count >= 10)
    // Reserved .invalid fixture suffixes never address an outside service.
    rules += (1...120).map { rule("suffix", "weave-fixture-\($0).invalid", "direct") }
}
rules += [rule("network","tcp","direct"), rule("network","udp","direct")]
defaults.set(try JSONSerialization.data(withJSONObject:["rules":rules,"apps":appRules]), forKey:"weave.macos.routing.v1")
if stress {
    let receipt = ["subscriptions": library.count, "declaredNodes": 2500, "applicationRules": appRules.count, "localRules": rules.count]
    let path = URL(fileURLWithPath: CommandLine.arguments[2]).deletingLastPathComponent().appendingPathComponent("weave-qa-stress-receipt.json")
    try JSONSerialization.data(withJSONObject: receipt, options: .sortedKeys).write(to: path)
}
defaults.set(try JSONSerialization.data(withJSONObject:["subscriptionID":id,"nodeNames":[id:"Node 1"]]), forKey:"weave.macos.connection-selection.v1")
defaults.synchronize()
SWIFT
swift "$w/seed.swift" "$key" "$library/subscriptions.enc"
security create-keychain -p measure "$w/measure.keychain"
security set-keychain-settings "$w/measure.keychain"
security unlock-keychain -p measure "$w/measure.keychain"
security default-keychain -d user -s "$w/measure.keychain"
security list-keychains -d user -s "$w/measure.keychain" "${previous[@]}"
security add-generic-password -A -s io.weave.client.macos -a subscription-master-key-v1 -X "$key" "$w/measure.keychain"
partitions=apple-tool:,apple:
for item in "$old" "$new"; do
  hash="$(codesign -dvvv "$item" 2>&1 | sed -n 's/^CDHash=//p')"
  test -n "$hash"
  partitions+=",cdhash:$hash"
done
security set-generic-password-partition-list -S "$partitions" -s io.weave.client.macos -a subscription-master-key-v1 -k measure "$w/measure.keychain" >/dev/null
defaults write io.weave.client.macos weave.macos.permission-guide -bool true
defaults write io.weave.client.macos weave.macos.auto-update-app -bool false
defaults write io.weave.client.macos weave.macos.reconnect-on-failure -bool true
defaults write io.weave.client.macos weave.macos.language -string zh-CN
defaults write io.weave.client.macos weave.macos.menu-bar -bool true
defaults write io.weave.client.macos weave.macos.palette -string system
defaults write io.weave.client.macos weave.macos.app-lock -bool false
sw_vers; sysctl -n hw.model hw.memsize hw.logicalcpu
set +e
python3 -u "$tools/profile.py" "$out" "$w" "$old" "$new" "$probe"
profile_status=$?
verify_status=1
if [[ -s "$out/raw-resources.jsonl" ]]; then
  python3 "$tools/verify-resource.py" "$out/raw-resources.jsonl" > "$out/resource-verified.json"
  verify_status=$?
fi
python3 "$tools/verify-interactions.py" "$out" > "$out/interaction-verified.json"
interaction_status=$?
set -e
printf '{"profileExit":%s,"rawResourceVerifierExit":%s,"interactionVerifierExit":%s}\n' "$profile_status" "$verify_status" "$interaction_status" > "$out/measurement-terminal.json"
[[ "$profile_status" == 0 && "$verify_status" == 0 && "$interaction_status" == 0 ]]
