#!/bin/bash
# Only the component and its native drawing dependencies, no app, network or signing.
set -euo pipefail
test "$RUNNER_ENVIRONMENT" = github-hosted
test "$GITHUB_REPOSITORY_ID" = 1335945585
test "$(uname -m)" = arm64
work="$(mktemp -d)"
out="$RUNNER_TEMP/motion"
mkdir -p "$out"
defaults write com.apple.universalaccess reduceMotion -bool false
src=macos/Sources/WeaveMac
shasum -a 256 "$src/UI/WeaveStrands.swift" "$src/UI/OneStroke.swift"
{
  sed '/^struct WeaveRaised:/,$d' "$src/UI/WeaveTheme.swift"
  sed '/^final class MonetHeader/,$d' "$src/UI/MonetArt.swift" | sed '$d'
  sed -n '/^extension Color {/,/^}/p' "$src/Pages/SettingsView.swift"
  sed -n '/^enum WeaveResources {/,/^}/p' "$src/Routing/ServiceCatalog.swift"
} > "$work/Palette.swift"
swiftc -swift-version 6 -parse-as-library -O "$src/UI/WeaveStrands.swift" "$src/UI/OneStroke.swift" "$work/Palette.swift" macos/Tools/Comparison/Record.swift -o "$work/record"
"$work/record" "$out"
# This GIF contains solely the component's composited ink on a white background.
python3 - "$out" <<'PY'
import pathlib,sys,base64,hashlib
gif=(pathlib.Path(sys.argv[1])/'motion.gif').read_bytes()
assert gif.startswith(b'GIF') and len(gif)<2_000_000
print('MOTION-DIGEST',hashlib.sha256(gif).hexdigest(),len(gif))
for i in range(0,len(gif),30120):print("MOTION-PART",i,base64.b64encode(gif[i:i+30120]).decode())
PY
