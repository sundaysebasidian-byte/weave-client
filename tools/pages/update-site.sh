#!/usr/bin/env bash
# 用 GitHub 上已公开的发布数据，重新生成网站的「功能」(features.html)、「下载」(index.html) 和「所有版本」(releases.html)，
# 并同步「更新记录」(quality-log.html) 的顶部导航。
# 发版时在 gh-pages 检出里加完更新记录条目、发布转正式之后运行，然后一起提交。
#
# 用法：tools/pages/update-site.sh <gh-pages 检出目录>
set -euo pipefail

site="${1:?用法：tools/pages/update-site.sh <gh-pages 检出目录>}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
[ -f "$site/quality-log.html" ] || { echo "停止：$site 里没有 quality-log.html，不像 gh-pages 检出" >&2; exit 1; }

data="$(mktemp)"
trap 'rm -f "$data"' EXIT
gh api 'repos/sundaysebasidian-byte/weave-client/releases?per_page=100' --paginate > "$data"

python3 -I "$here/build_pages.py" "$site" "$data"
if git -C "$site" rev-parse --git-dir >/dev/null 2>&1; then
  git -C "$site" status --short -- features.html index.html releases.html quality-log.html guide/
fi
