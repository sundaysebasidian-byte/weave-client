# After the states: connected, closed, with steady traffic, sampled over time. Runs inside measure-resources.sh's setup.
minutes="${SOAK_MINUTES:-20}"
for item in "$@"; do
  name="${item%%=*}"; app="${item#*=}"
  defaults write io.weave.client.macos weave.macos.connect-at-launch -bool true
  if [[ -n "${SOAK_STACKS:-}" ]]; then open --env MallocStackLogging=lite "$app"; else open "$app"; fi
  sleep 25; pages 1 "$name"; sleep 5
  p="$(pgrep -n -f "$app/Contents/MacOS/WeaveMac")"
  osascript -e 'tell application "System Events" to keystroke "w" using command down' || true
  sleep 10
  port="$(scutil --proxy | awk '/HTTPPort/ { print $3 }')"; echo "port $port"
  ( end=$((SECONDS + minutes * 60)); while (( SECONDS < end )); do curl -s --max-time 30 --parallel --parallel-max 12 --limit-rate 200k -x "http://127.0.0.1:$port" -o /dev/null "http://$address:18998/blob?[1-24]" || true; sleep 2; done ) >/dev/null 2>&1 &
  for (( m = 0; m <= minutes; m += 5 )); do classes "$name" "soak-${m}min" "$p"; (( m < minutes )) && sleep 290; done
  top="$out/$name-soak-${minutes}min.heap.txt"; echo "--- $name classes after $minutes minutes"; sed -n '/COUNT/,$p' "$top" | cut -c1-150 | sed -n 1,60p || true
  { sudo vmmap -summary "$p"; } | sed -n '/REGION TYPE/,$p' | cut -c1-130 || true
  if [[ -n "${SOAK_STACKS:-}" ]]; then sudo malloc_history "$p" -allBySize > "$out/$name.stacks.txt" 2>&1 || true; python3 scratch/stacks.py "$out/$name.stacks.txt" || true; fi
  quit "$app"; wait $! 2>/dev/null || true
done
