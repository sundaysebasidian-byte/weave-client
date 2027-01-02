#!/bin/bash
# Closes and reopens a packaged Weave.app the ways a person does, on a CI runner. A closed window must
# take the Dock icon with it and leave the app running; each way back must bring both back.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Disposable CI runner only'; exit 64; }
app="${1:?usage: test-background.sh PATH/Weave.app [EVIDENCE_DIRECTORY]}"
evidence="${2:-$(mktemp -d)}"
mkdir -p "$evidence"
w="$(mktemp -d)"
trap 'pkill -f "$app/Contents/MacOS/WeaveMac" || true; rm -rf "$w"' EXIT
cat > "$w/look.swift" <<'SWIFT'
import AppKit
// Dock icon, windows on screen, in front.
guard let pid = Int32(CommandLine.arguments[1]), let app = NSRunningApplication(processIdentifier: pid) else { print("gone"); exit(0) }
let windows = (CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] ?? [])
    .filter { $0[kCGWindowOwnerPID as String] as? Int32 == pid && $0[kCGWindowLayer as String] as? Int == 0 }
let front = NSWorkspace.shared.frontmostApplication?.processIdentifier == pid
print(app.activationPolicy == .regular ? "dock" : "no-dock", windows.isEmpty ? "no-window" : "window", front ? "front" : "behind")
SWIFT
swiftc -O "$w/look.swift" -o "$w/look"
expect() { # what wanted
  local seen=''
  for _ in {1..40}; do
    seen="$("$w/look" "$pid")"
    [[ "$seen" == $2 ]] && { echo "PASS $1 ($seen)"; return; }
    sleep 0.25
  done
  screencapture -x "$evidence/failed.png" || true
  echo "FAIL $1: wanted $2, saw $seen" >&2
  exit 1
}
tell() { osascript -e "tell application \"System Events\" to tell process \"WeaveMac\" to $1" >/dev/null; }
close_button='click (first button of window 1 whose subrole is "AXCloseButton")'
start() {
  open "$app"
  for _ in {1..40}; do pid="$(pgrep -n -f "$app/Contents/MacOS/WeaveMac" || true)"; [[ -n "$pid" ]] && return; sleep 0.25; done
  echo 'Weave did not start' >&2; exit 1
}

defaults write io.weave.client.macos weave.macos.permission-guide -bool true
start
expect 'the window opens' 'dock window front'
ps eww -p "$pid" | grep 'MallocSpaceEfficient=1' >/dev/null || { echo 'FAIL freed memory is kept: Info.plist did not reach the allocator' >&2; exit 1; }
echo 'PASS the allocator gives freed memory back'
sleep 3
tell "$close_button"
expect 'the close button leaves only the menu bar item' 'no-dock no-window behind'
screencapture -x "$evidence/closed.png" || true
open "$app"
expect 'opening the app again brings the same one back' 'dock window front'
sleep 2
tell 'keystroke "w" using command down'
expect 'Command-W does the same as the button' 'no-dock no-window behind'
tell 'click menu bar item 1 of menu bar 2'
sleep 1
screencapture -x "$evidence/menu.png" || true
tell 'click menu item -2 of menu 1 of menu bar item 1 of menu bar 2'
expect 'the menu bar item opens the window' 'dock window front'
for _ in {1..6}; do tell "$close_button"; sleep 0.3; open "$app"; sleep 0.5; done
expect 'quick closing and opening ends with the window' 'dock window front'
tell "$close_button"
expect 'and closes once more' 'no-dock no-window behind'
tell 'click menu bar item 1 of menu bar 2'
sleep 1
tell 'click menu item -1 of menu 1 of menu bar item 1 of menu bar 2'
expect 'the menu quits the app' 'gone'
start
expect 'it opens normally after being quit without a window' 'dock window front'
sleep 2
tell 'keystroke "q" using command down'
expect 'Command-Q quits' 'gone'
start
expect 'it opens once more' 'dock window front'
sleep 2
kill "$pid"
expect 'a request to end from another program quits it in order' 'gone'
