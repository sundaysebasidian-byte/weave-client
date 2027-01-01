#!/bin/bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted && "$(uname -m)" == arm64 && "${GITHUB_REPOSITORY_ID:-}" == 1335945585 && "${GITHUB_REF:-}" == refs/heads/qa/macos-044-next-architecture-0101 ]] || exit 64
out="$1"; old="$2"; new="$3"
test "$out" = "$RUNNER_TEMP/art-proof"
test "$old" = "$RUNNER_TEMP/old/Weave.app"
test "$new" = "$RUNNER_TEMP/new/Weave.app"
test -z "$(pgrep -x WeaveMac || true)"
test -z "$(pgrep -x mihomo || true)"
test -z "$(pgrep -x WeaveCoreServiceHost || true)"
w="$(mktemp -d "$RUNNER_TEMP/art.XXXXXX")"
tools="$PWD/macos/Tools/PresentationQA"
mkdir -p "$out"
clang -Wall -Werror -O2 "$tools/usage.c" -o "$w/usage"
swiftc "$tools/owned-ui.swift" -o "$w/owned-ui"
swiftc "$tools/network-state.swift" -o "$w/network-state"
swiftc -parse-as-library "$tools/analyze-frames.swift" -o "$w/analyze-frames"
codesign --verify --deep --strict -R '=identifier "io.weave.client.macos" and certificate leaf = H"B084291FCB0CB32612587DAE7C7F4E21B7AEF099"' "$old"
codesign --verify --deep --strict "$new"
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
  [[ -z "$(pgrep -x WeaveCoreServiceHost || true)" ]] || service=false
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
let hex=Array(CommandLine.arguments[1].utf8)
let key=Data(stride(from:0,to:hex.count,by:2).map{UInt8(String(decoding:hex[$0..<$0+2],as:UTF8.self),radix:16)!})
let id=UUID().uuidString
let nodes=(1...150).map{"  - {name: 'Node \(String($0))', type: http, server: example.invalid, port: 9}"}
let library:[[String:Any]]=[["id":id,"name":"Sample","source":"","nodeCount":nodes.count,"updatedAt":0,
                             "payload":"proxies:\n"+nodes.joined(separator:"\n")+"\n"]]
let sealed=try AES.GCM.seal(JSONSerialization.data(withJSONObject:library),using:SymmetricKey(data:key))
try sealed.combined!.write(to:URL(fileURLWithPath:CommandLine.arguments[2]))
let defaults=UserDefaults(suiteName:"io.weave.client.macos")!
defaults.set(try JSONSerialization.data(withJSONObject:["subscriptionID":id,"nodeNames":[id:"Node 1"]]),forKey:"weave.macos.connection-selection.v1")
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
defaults write io.weave.client.macos weave.macos.reconnect-on-failure -bool false
defaults write io.weave.client.macos weave.macos.language -string zh-CN
defaults write io.weave.client.macos weave.macos.menu-bar -bool true
defaults write io.weave.client.macos weave.macos.palette -string system
defaults write io.weave.client.macos weave.macos.app-lock -bool false
sw_vers; sysctl -n hw.model hw.memsize hw.logicalcpu
set +e
python3 -u "$tools/art-journey.py" "$out" "$w" "$old" "$new"
status=$?
set -e
printf '{"artJourneyExit":%s}\n' "$status" > "$out/measurement-terminal.json"
exit "$status"
