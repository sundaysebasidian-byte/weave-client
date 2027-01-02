#!/bin/bash
# Memory and processor use of installed apps in the same states on a CI runner, for comparing builds.
# It seeds a throwaway subscription library in the runner's keychain, so it runs nowhere else.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Disposable CI runner only'; exit 64; }
out="${1:?usage: measure-resources.sh OUTPUT_DIRECTORY NAME=PATH.app...}"; shift
seconds="${MEASURE_SECONDS:-30}"
mkdir -p "$out"
w="$(mktemp -d)"
library="$HOME/Library/Application Support/Weave"

# A proxy that reaches the real network, so that a connection measures as connected.
cat > "$w/proxy.py" <<'PY'
import select, socket, socketserver
class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        host, port = self.rfile.readline().split()[1].decode().rsplit(':', 1)
        while self.rfile.readline().strip(): pass
        with socket.create_connection((host, int(port)), 10) as there:
            self.wfile.write(b'HTTP/1.1 200 OK\r\n\r\n')
            pair = [self.connection, there]
            while True:
                for source in select.select(pair, [], [])[0]:
                    data = source.recv(65536)
                    if not data: return
                    pair[source is self.connection].sendall(data)
class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = daemon_threads = True
Server(('0.0.0.0', 18999), Handler).serve_forever()
PY
python3 "$w/proxy.py" 2>/dev/null &
proxy=$!
mkdir "$w/files" && head -c 1048576 /dev/urandom > "$w/files/blob"
python3 - "$w/files" <<'PY' >/dev/null 2>&1 &
import functools, http.server, sys
handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=sys.argv[1])
http.server.ThreadingHTTPServer(('0.0.0.0', 18998), handler).serve_forever()
PY
files=$!
trap 'kill $proxy $files 2>/dev/null || true; rm -rf "$w"' EXIT

key="$(openssl rand -hex 32)"
cat > "$w/seed.swift" <<'SWIFT'
import CryptoKit
import Foundation
let hex = Array(CommandLine.arguments[1].utf8)
let key = Data(stride(from: 0, to: hex.count, by: 2).map { UInt8(String(decoding: hex[$0..<$0 + 2], as: UTF8.self), radix: 16)! })
let count = Int(CommandLine.arguments[4])!
// Names, fields and a version to go back to, as subscriptions have them.
let regions = ["🇭🇰 香港 IEPL", "🇯🇵 日本 东京 BGP", "🇸🇬 新加坡 专线", "🇺🇸 美国 洛杉矶", "🇹🇼 台湾 家宽", "🇩🇪 德国 法兰克福"]
func list(_ part: Int, _ size: Int) -> String {
    "proxies:\n" + (1...size).map { "  - {name: '\(regions[$0 % 6]) \(part)-\($0) | x\($0 % 3 + 1)', type: http, server: \(CommandLine.arguments[3]), port: 18999, username: 'u\(UUID().uuidString)', password: '\(UUID().uuidString)'}" }.joined(separator: "\n") + "\n"
}
let library: [[String: Any]] = (1...3).map { part in
    ["id": UUID().uuidString, "name": "订阅 \(part)", "source": "https://example.invalid/\(part)", "nodeCount": count / 3, "updatedAt": Date().timeIntervalSinceReferenceDate,
     "checkedAt": Date().timeIntervalSinceReferenceDate, "payload": list(part, count / 3), "previous": list(part, count / 3)]
}
let sealed = try AES.GCM.seal(JSONSerialization.data(withJSONObject: library), using: SymmetricKey(data: key))
try sealed.combined!.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
SWIFT
mkdir -p "$library"
address="$(ipconfig getifaddr en0 || echo 127.0.0.1)"
swift "$w/seed.swift" "$key" "$library/subscriptions.enc" "$address" "${MEASURE_NODES:-150}"
# A keychain of its own, so that its password is known and the apps can be allowed without a prompt.
security create-keychain -p measure "$w/measure.keychain"
security set-keychain-settings "$w/measure.keychain"
security unlock-keychain -p measure "$w/measure.keychain"
security default-keychain -d user -s "$w/measure.keychain"
security list-keychains -d user -s "$w/measure.keychain" "$HOME/Library/Keychains/login.keychain-db"
security add-generic-password -A -s io.weave.client.macos -a subscription-master-key-v1 -X "$key" "$w/measure.keychain"
partitions=apple-tool:,apple:
for item in "$@"; do
  hash="$(codesign -dvvv "${item#*=}" 2>&1 | sed -n 's/^CDHash=//p')"
  partitions+=",cdhash:$hash"
done
security set-generic-password-partition-list -S "$partitions" -s io.weave.client.macos -a subscription-master-key-v1 -k measure "$w/measure.keychain" >/dev/null
defaults write io.weave.client.macos weave.macos.permission-guide -bool true
defaults write io.weave.client.macos weave.macos.tun-enabled -bool false
defaults write io.weave.client.macos weave.macos.language zh-CN
defaults write io.weave.client.macos weave.macos.routing.v1 -data "$(printf %s '{"blockAds":true,"blockAdult":true,"services":{"ai":{"main":{}},"streaming":{"main":{}},"games":{"direct":{}},"development":{"main":{}}},"rules":[]}' | xxd -p | tr -d '\n')"
# Runner images turn motion off, which would hide what the animations cost.
echo "reduceMotion: $(defaults read com.apple.universalaccess reduceMotion 2>&1 || true)"
defaults write com.apple.universalaccess reduceMotion -bool false || sudo defaults write "$HOME/Library/Preferences/com.apple.universalaccess" reduceMotion -bool false || true
killall cfprefsd || true
echo "reduceMotion: $(defaults read com.apple.universalaccess reduceMotion 2>&1 || true)"

# A display with two pixels to the point, as Macs have; what windows and pictures cost depends on it.
cat > "$w/sharp.swift" <<'SWIFT'
import CoreGraphics
let display = CGMainDisplayID()
let modes = (CGDisplayCopyAllDisplayModes(display, [kCGDisplayShowDuplicateLowResolutionModes: true] as CFDictionary) as? [CGDisplayMode] ?? [])
let sharp = modes.filter { $0.pixelWidth == 2 * $0.width && $0.width >= 1280 && $0.height >= 800 }.min { $0.width < $1.width }
if let sharp { CGDisplaySetDisplayMode(display, sharp, nil) }
if let mode = CGDisplayCopyDisplayMode(display) { print("display \(mode.width)x\(mode.height) at \(mode.pixelWidth / mode.width)x") }
SWIFT
swiftc "$w/sharp.swift" -o "$w/sharp" && { "$w/sharp" & sleep 3; } || true

running() { pgrep -f "$1/Contents/|com.apple.WebKit\\.(WebContent|GPU|Networking)" || true; }
cputime() { { ps -o cputime= -p "$1" 2>/dev/null || true; } | awk -F: '{ s = 0; for (i = 1; i <= NF; i++) s = s * 60 + $i; if (NF) printf "%.2f", s }'; }
measure() { # name state app
  local pid pids windows before="$w/before" sum_cpu=0 sum_memory=0
  pids="$(running "$3")"; windows="$(pgrep -x WindowServer)"
  for pid in $pids $windows; do echo "$pid $(cputime "$pid")"; done > "$before"
  sleep "$seconds"
  for pid in $pids $windows; do
    local start now cpu memory command
    start="$(awk -v p="$pid" '$1 == p { print $2 }' "$before")"; now="$(cputime "$pid")"
    [[ -n "$now" ]] || continue
    cpu="$(awk -v a="$start" -v b="$now" -v s="$seconds" 'BEGIN { printf "%.2f", (b - a) / s * 100 }')"
    memory="$(megabytes "$pid")"
    command="$(basename "$(ps -o comm= -p "$pid" || echo gone)")"
    echo "$1,$2,$command,$cpu,$memory" >> "$out/processes.csv"
    if [[ "$pid" != "$windows" ]]; then
      sum_cpu="$(awk -v a="$sum_cpu" -v b="$cpu" 'BEGIN { print a + b }')"
      sum_memory="$(awk -v a="$sum_memory" -v b="$memory" 'BEGIN { print a + b }')"
    fi
  done
  # Where the memory sits, to find what is worth reducing.
  for pid in $pids; do
    command="$(basename "$(ps -o comm= -p "$pid" || echo gone)")"
    { sudo footprint -p "$pid"; sudo vmmap -summary "$pid"; } > "$out/$1-$2-$command.memory.txt" 2>&1 || true
  done
  # What is in use and what is freed but not given back, in each malloc zone of the app.
  pid="$(pgrep -n -f "$3/Contents/MacOS/" || true)"
  echo "$1 $2 malloc zones:"
  sed -n '/MALLOC ZONE/,$p' "$out/$1-$2-$(basename "$(ps -o comm= -p "$pid" || echo gone)").memory.txt" 2>/dev/null || true
  screencapture -x "$out/$1-$2.png" || true
  echo "$1,$2,TOTAL,$sum_cpu,$sum_memory" | tee -a "$out/processes.csv"
  classes "$1" "$2" "$pid"
}
classes() { # name state pid
  local h="$out/$1-$2.heap.txt"
  sudo heap -s "$3" > "$h" 2>&1 || true
  local live; live="$(awk '/^All zones:/ && /bytes\)/ { print $0 }' "$h" | tail -1)"
  echo "MAIN $1 $2 footprint=$(megabytes "$3") $(sudo footprint -p "$3" 2>/dev/null | awk '/phys_footprint_peak/ { print "peak=" $2 $3 }') $live"
  grep -E 'PropertyList.Element  |NSConcreteData|  CFData|Swift Metadata|SVGAttribute  |methodCache|StringStorage|non-object from|CFString  ' "$h" | head -14 | cut -c1-120 | sed 's/^/    /'
}
megabytes() { # pid
  sudo footprint -p "$1" 2>/dev/null | awk '/Footprint:/ { for (i = 1; i < NF; i++) if ($i == "Footprint:") { v = $(i + 1); u = $(i + 2) } } END { if (u == "KB") v /= 1024; if (u == "GB") v *= 1024; printf "%.1f", v }' || true
}
pages() { # seconds name
  # The rail's first row and the distance between rows changed with 0.5.0.
  local first=115 step=39
  [[ "$2" == Weave-0.[1-4].* ]] && { first=128; step=52; }
  osascript - "$first" "$step" "$1" <<'APPLE' || echo "pages of $2 not visited"
on run {firstRow, rowStep, pause}
  tell application "System Events" to tell process "WeaveMac"
    set {x, y} to position of window 1
    repeat with visit in {1, 2, 3, 4, 5, 0}
      click at {x + 100, y + firstRow + rowStep * visit}
      delay pause
    end repeat
  end tell
end run
APPLE
}
quit() {
  local pid
  for pid in $(pgrep -f "$1/Contents/MacOS/"); do kill "$pid" 2>/dev/null || true; done
  for _ in {1..20}; do pgrep -f "$1/Contents/" >/dev/null || break; sleep 0.5; done
  sudo pkill -9 -f "$1/Contents/" || true
  pkill -f com.apple.WebKit || true
  sleep 2
}

echo 'app,state,process,cpu_percent,footprint_mb' > "$out/processes.csv"
for item in "$@"; do
  name="${item%%=*}"; app="${item#*=}"
  for state in ${MEASURE_STATES:-idle connected}; do
    [[ "$state" == connected && "$name" != Weave* ]] && continue
    defaults write io.weave.client.macos weave.macos.connect-at-launch -bool "$([[ "$state" == connected ]] && echo true || echo false)"
    defaults write io.weave.client.macos weave.macos.palette "$([[ "$name" == *painted ]] && echo sunrise || echo system)"
    open "$app"
    sleep 35
    measure "$name" "$state-window-open" "$app"
    if [[ "$name" == Weave* ]]; then sample "$(pgrep -n -f "$app/Contents/MacOS/WeaveMac")" 5 -file "$out/$name-$state.sample.txt" >/dev/null 2>&1 || true; fi
    if [[ -n "${MEASURE_TOUR:-}" && "$name" == Weave* ]]; then
      # Every page once, then home again: what a person's ordinary visit leaves behind.
      pages 3 "$name"
      # Longer than pages are kept.
      sleep 55
      measure "$name" "$state-toured" "$app"
    fi
    osascript -e 'tell application "System Events" to keystroke "w" using command down' || echo "window of $name not closed"
    sleep 12
    measure "$name" "$state-window-closed" "$app"
    port="$(scutil --proxy | awk '/HTTPPort/ { print $3 }')"
    if [[ -n "${MEASURE_DOWNLOADS:-}" && -n "$port" ]]; then
      curl -s --parallel --parallel-max 50 -x "http://127.0.0.1:$port" -o /dev/null -w '%{http_code}\n' "http://$address:18998/blob?[1-$MEASURE_DOWNLOADS]" | sort | uniq -c
      sleep 20
      measure "$name" "$state-after-downloads" "$app"
    fi
    if [[ -n "${MEASURE_CYCLES:-}" && "$name" == Weave* ]]; then
      # Opening, visiting every page and closing again must come back to the same size.
      for (( cycle = 1; cycle <= MEASURE_CYCLES; cycle++ )); do
        open "$app"; sleep 2; pages 0.6 "$name"
        osascript -e 'tell application "System Events" to keystroke "w" using command down' || true
        sleep 2
        echo "$name cycle $cycle $(megabytes "$(pgrep -n -f "$app/Contents/MacOS/WeaveMac")")"
      done
      sleep 12
      measure "$name" "$state-cycled-$MEASURE_CYCLES" "$app"
      sudo leaks "$(pgrep -n -f "$app/Contents/MacOS/WeaveMac")" > "$out/$name-$state.leaks.txt" 2>&1 || true
      grep -E 'leaks for|ROOT' "$out/$name-$state.leaks.txt" | head -40 || true
    fi
    quit "$app"
  done
done
cat "$out/processes.csv"
