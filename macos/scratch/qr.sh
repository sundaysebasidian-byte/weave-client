#!/bin/bash
# Picks a QR picture through the app's real open panel.
set -uo pipefail
app="$1" out="$2"; mkdir -p "$out"; w="$(mktemp -d)"
link="weave://lan/v1/$(printf 'a%.0s' {1..32})?host=192.168.1.20&port=40000#BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc"
cat > "$w/make.swift" <<'SWIFT'
import AppKit
import CoreImage.CIFilterBuiltins
let filter = CIFilter.qrCodeGenerator(); filter.message = Data(CommandLine.arguments[1].utf8)
let image = CIContext().createCGImage(filter.outputImage!.transformed(by: .init(scaleX: 9, y: 9)), from: filter.outputImage!.extent.applying(.init(scaleX: 9, y: 9)))!
try NSBitmapImageRep(cgImage: image).representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
SWIFT
swift "$w/make.swift" "$link" /tmp/code.png && ls -l /tmp/code.png
defaults write io.weave.client.macos weave.macos.permission-guide -bool true
open "$app"; sleep 12
for turn in 1 2; do
osascript - <<'APPLE'
on run
  tell application "System Events" to tell process "WeaveMac"
    set frontmost to true
    set {x, y} to position of window 1
    click at {x + 100, y + 115 + 39 * 3}
    delay 2
    set seen to ""
    set all to entire contents of window 1
    repeat with e in all
      try
        if role of e is "AXButton" then
          set t to ""
          try
            set t to t & (name of e as text)
          end try
          try
            set t to t & "/" & (description of e as text)
          end try
          try
            set t to t & "/" & (title of e as text)
          end try
          set seen to seen & "; " & t
          if t contains "QR" then
            click e
            return "clicked " & t
          end if
        end if
      end try
    end repeat
    return seen
  end tell
end run
APPLE
sleep 3; screencapture -x "$out/panel-$turn.png"
osascript -e 'tell application "System Events"
 keystroke "g" using {command down, shift down}
 delay 1.5
 keystroke "/tmp/code.png"
 delay 1
 key code 36
 delay 1.5
 key code 36
end tell'
sleep 4; screencapture -x "$out/read-$turn.png"
pid="$(pgrep -n -f "$app/Contents/MacOS/WeaveMac" || true)"; echo "turn $turn pid ${pid:-GONE}"
osascript -e 'tell application "System Events" to tell process "WeaveMac"
set out to ""
repeat with e in (get entire contents of window 1)
try
if role of e is in {"AXTextField", "AXStaticText"} then set out to out & " | " & (value of e as text)
end try
end repeat
return out
end tell' 2>&1 | cut -c1-900
[[ -n "$pid" ]] && sudo footprint -p "$pid" | grep Footprint
done
ls "$HOME/Library/Logs/DiagnosticReports" | grep Weave
pkill -f "$app/Contents/MacOS/WeaveMac"
exit 0
