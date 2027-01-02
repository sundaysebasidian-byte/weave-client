#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export WEAVE_ASSETS_DIR="${WEAVE_ASSETS_DIR:-$(cd ../app/src/main/assets && pwd):$PWD/Resources}"
developer_dir="$(xcode-select -p)"
test_flags=(--disable-xctest)
# Apple's standalone CLT includes Testing but some releases omit its search paths.
if [[ "$developer_dir" == */CommandLineTools && -d "$developer_dir/Library/Developer/Frameworks/Testing.framework" ]]; then
  test_flags+=(
    -Xswiftc "-F$developer_dir/Library/Developer/Frameworks"
    -Xlinker "-F$developer_dir/Library/Developer/Frameworks"
    -Xlinker -rpath -Xlinker "$developer_dir/Library/Developer/Frameworks"
    -Xlinker -rpath -Xlinker "$developer_dir/Library/Developer/usr/lib")
fi
status=0
swift test "${test_flags[@]}" "$@" || status=$?

# Only the hardcoded, synthetic connection examples are eligible for inline PR
# review. All full-size pictures and native frames stay in the usual UI artifact.
if [[ -n "${WEAVE_UI_SNAPSHOT_DIR:-}" && "${GITHUB_EVENT_NAME:-}" == pull_request ]]; then
  thumb="$(mktemp -d)"
  trap 'rm -f "$thumb/example.jpg"; rmdir "$thumb"' EXIT
  printf '%s\n' '::group::Connection fixture thumbnails (JPEG)'
  for fixture in power-system-light power-system-dark connected-light connected-dark failed-light painted-waterLilies-light painted-twilight-dark connected-de connected-ar mini mini-locked ring-connected-2x frame-12 frame-38 frame-55 frame-67 frame-87; do
    file="$WEAVE_UI_SNAPSHOT_DIR/$fixture.png"
    [[ -f "$file" ]] || continue
    sips -s format jpeg -s formatOptions 66 -Z 672 "$file" --out "$thumb/example.jpg" >/dev/null
    printf "FIXTURE-%s " "$fixture"
    base64 -i "$thumb/example.jpg" | tr -d '\n'
    printf '\n'
  done
  printf '%s\n' '::endgroup::'
fi
exit "$status"
