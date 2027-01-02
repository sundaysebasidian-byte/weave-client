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
    repeat with visit in {4, 5, 3, 2, 1}
      click at {x + 100, y + 115 + 39 * visit}
      delay 1.5
      repeat with b in (every UI element of window 1 whose role is "AXButton") & (buttons of entire contents of window 1)
        try
          set t to (name of b as text) & "/" & (description of b as text)
          if t contains "QR image" or t contains "二维码图片" then
            log "page " & visit & " " & t
            click b
            return "clicked"
          end if
        end try
      end repeat
    end repeat
    set l to {}
    repeat with e in entire contents of window 1
      try
        if role of e is "AXButton" then set end of l to (name of e as text) & "/" & (description of e as text)
      end try
    end repeat
    return l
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
osascript -e 'tell application "System Events" to tell process "WeaveMac" to get value of every text field of entire contents of window 1' -e 'return result' 2>&1 | cut -c1-400
[[ -n "$pid" ]] && sudo footprint -p "$pid" | grep Footprint
done
ls "$HOME/Library/Logs/DiagnosticReports" | grep Weave
pkill -f "$app/Contents/MacOS/WeaveMac"
exit 0
