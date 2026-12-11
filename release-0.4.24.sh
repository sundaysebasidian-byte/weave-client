#!/usr/bin/env bash
# Weave Next for Android 0.4.24 (Build 146) 发布脚本，在持有生产签名密钥的 Mac 上运行。
#
#   第一步（打 tag、签名打包、校验、生成源码包和许可证包、建草稿，不公开）：
#     cd <本地 weave-client 仓库根目录> && bash release-0.4.24.sh
#   第二步（读回草稿里的 APK 再核对一次 SHA-256，公开并设为 Latest，更新官网下载页和更新记录页）：
#     bash release-0.4.24.sh publish
#
# 需要：gh 已登录（仓库所有者账号）、python3、rg、JDK 17、Android SDK（build-tools 36.0.0、
#       NDK 和 CMake 按 app/build.gradle.kts 的锁定版本），以及 ~/.gradle/gradle.properties 里
#       weaveReleaseKeystore 等四项签名配置（0.4.23 用的那套）。
set -euo pipefail

REPO=sundaysebasidian-byte/weave-client
VER=0.4.24; BUILD=146
PREV_VER=0.4.23; PREV_BUILD=145
PREV_COMMIT=9a757a7b35c549af9287ad828ff31f2997794925
COMMIT=67ee9a8a9c11e64424f7b1051e97337e7cfa55fc           # PR #136 合并到 main 的提交
TAG="weave-next-v$VER"; PREV_TAG="weave-next-v$PREV_VER"
TITLE="Weave Next for Android $VER · Build $BUILD"
NAME="Weave-Next-$VER-build$BUILD-arm64-v8a.apk"
SRCZIP="Weave-Next-$VER-build$BUILD-ARM64-Corresponding-Source.zip"
NOTZIP="Weave-Next-$VER-build$BUILD-ARM64-Notices.zip"
PREV_NAME="Weave-Next-$PREV_VER-build$PREV_BUILD-arm64-v8a.apk"
PREV_SRCZIP="Weave-Next-$PREV_VER-build$PREV_BUILD-ARM64-Corresponding-Source.zip"
PREV_NOTZIP="Weave-Next-$PREV_VER-build$PREV_BUILD-ARM64-Notices.zip"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; export ANDROID_HOME="$SDK"
BT="$SDK/build-tools/36.0.0"
OUT="$HOME/weave-release-$VER"; mkdir -p "$OUT"

die() { echo "停止：$*" >&2; exit 1; }
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
test -f app/build.gradle.kts && test -f core-lock.properties || die "请在 weave-client 仓库根目录运行"
case "$COMMIT" in __*) die "脚本里的 COMMIT 还没填" ;; esac
gh auth status >/dev/null 2>&1 || die "gh 未登录"

publish() {
  SHA_LOCAL="$(cat "$OUT/apk.sha256")" || die "没有第一步的结果，请先运行第一步"
  rm -rf "$OUT/readback"; mkdir -p "$OUT/readback"
  gh release download "$TAG" -R "$REPO" -D "$OUT/readback" -p "$NAME"
  test "$(sha "$OUT/readback/$NAME")" = "$SHA_LOCAL" || die "草稿里的 APK 与本地签名产物不一致"
  test "$(gh release view "$TAG" -R "$REPO" --json isDraft -q .isDraft)" = "true" || echo "提醒：$TAG 已经不是草稿"
  gh release edit "$TAG" -R "$REPO" --draft=false --latest
  test "$(gh api "repos/$REPO/releases/latest" -q .tag_name)" = "$TAG" || die "Latest 没有指向 $TAG"
  echo "已公开：$(gh release view "$TAG" -R "$REPO" --json url -q .url)"

  # 官网下载页和更新记录页（gh-pages），走 PR 合并，和 0.4.23 一样
  DATE="$(TZ=Asia/Shanghai date +%F)"
  WT="$OUT/gh-pages"; BR="release/pages-$VER"
  git fetch origin gh-pages
  rm -rf "$WT"; git worktree prune
  git worktree add -B "$BR" "$WT" origin/gh-pages
  python3 -I - "$WT" "$SHA_LOCAL" "$DATE" <<'PY'
import sys, re
wt, sha, date = sys.argv[1:4]
V, B, PV, PB = '0.4.24', '146', '0.4.23', '145'
idx = f'{wt}/index.html'
s = open(idx, encoding='utf-8').read()
old_sha = re.search(r'<code id="android-sha256">([0-9a-f]{64})</code>', s).group(1)
for a, b in [(f'<strong>v{PV}</strong> <span>Build {PB}</span>', f'<strong>v{V}</strong> <span>Build {B}</span>'),
             (f'weave-next-v{PV}/Weave-Next-{PV}-build{PB}-arm64-v8a.apk', f'weave-next-v{V}/Weave-Next-{V}-build{B}-arm64-v8a.apk'),
             (f'releases/tag/weave-next-v{PV}"', f'releases/tag/weave-next-v{V}"'),
             (f'<code id="android-sha256">{old_sha}</code>', f'<code id="android-sha256">{sha}</code>')]:
    assert s.count(a) == 1, a
    s = s.replace(a, b)
open(idx, 'w', encoding='utf-8').write(s)

q = f'{wt}/quality-log.html'
s = open(q, encoding='utf-8').read()
if 'id="v0-4-24"' in s:
    print('更新记录页已有 0.4.24 条目，只更新下载页')
else:
    latest = '<span class="latest"><span class="zh">最新</span><span class="en" lang="en">Latest</span></span>'
    anchor = '<article id="v0-4-23" class="entry" data-tab="android" tabindex="-1">'
    i = s.index(anchor); j = s.index('</article>', i)
    s = s[:i] + s[i:j].replace(latest, '') + s[j:]
    items = [
     ("点击底栏非相邻页面时直接到达，不再经过中间页；相邻页面滑动更跟手。", "Tapping a non-adjacent tab in the bottom bar goes straight there instead of passing through the pages in between, and swiping between neighbors follows your finger more closely."),
     ("新增「跟随系统外观」并设为默认，随手机深浅色自动切换；所有深色主题都使用石墨质感。", "A new Follow system appearance option, now the default, switches between light and dark with the phone. Every dark theme uses the graphite finish."),
     ("订阅页支持下拉刷新；应用内提示统一为一种样式；界面文字不再小于 12sp。", "Pull to refresh on the Subscriptions page, one notice style across the app, and no interface text smaller than 12sp."),
     ("平板和横屏下内容与底栏限制最大宽度；底栏标签放不下时单独截断，不会全部隐藏。", "Content and the bottom bar have a maximum width on tablets and in landscape. A tab label that doesn't fit is shortened on its own instead of hiding every label."),
    ]
    lis = ''.join(f'<li class="item change-item" id="v0-4-24-i-{n}" tabindex="-1"><span class="dot" aria-hidden="true">·</span><span class="change-text"><span class="zh">{zh}</span><span class="en" lang="en">{en}</span></span></li>' for n, (zh, en) in enumerate(items, 1))
    art = (f'<article id="v0-4-24" class="entry" data-tab="android" tabindex="-1"><div class="stamp"><h2><a href="#v0-4-24-notes" data-release="https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.24">v0.4.24</a>{latest}</h2><time datetime="{date}">{date}</time></div>'
           '<div class="card"><h3><span class="zh">跳页直达与跟随系统外观</span><span class="en" lang="en">Direct tab jumps and Follow system appearance</span></h3>'
           '<p><span class="zh">底栏切页更顺，深浅色跟随手机，订阅页可下拉刷新。</span><span class="en" lang="en">Smoother tab switching, light and dark that follow the phone, and pull to refresh on Subscriptions.</span></p>'
           '<details class="group" id="v0-4-24-notes"><summary><span class="count" data-build="Build 146">v0.4.24</span><svg class="chev" aria-hidden="true" viewBox="0 0 24 24"><use href="#i-down"/></svg></summary>'
           '<div class="items" id="v0-4-24-details"><section class="change-group" aria-labelledby="v0-4-24-i"><h4 id="v0-4-24-i"><span class="zh">改进</span><span class="en" lang="en">Improvement</span></h4>'
           f'<ul role="list">{lis}</ul></section></div></details></div></article>')
    s = s.replace(anchor, art + '\n' + anchor, 1)
    open(q, 'w', encoding='utf-8').write(s)
print('gh-pages 文件已更新')
PY
  git -C "$WT" add index.html quality-log.html
  git -C "$WT" -c user.name="sebasidian sunday" -c user.email=sundaysebasidian@gmail.com \
    commit -q -m "Update Android download and changelog for Weave Next $VER"
  git -C "$WT" push -u origin "$BR"
  PR="$(gh pr create -R "$REPO" --base gh-pages --head "$BR" \
    --title "Update Android download and changelog for Weave Next $VER" \
    --body "Points the download page at $TAG (Build $BUILD, SHA-256 $SHA_LOCAL) and adds the $VER changelog entry.")"
  gh pr merge "$PR" -R "$REPO" --squash --delete-branch
  git worktree remove --force "$WT" || true
  echo "完成：$TAG 已公开为 Latest，下载页和更新记录页已合并（GitHub Pages 约 1 分钟后生效）"
}

if [ "${1:-}" = "publish" ]; then publish; exit 0; fi

test -z "$(git status --porcelain)" || die "工作区有未提交改动"
grep -q '^weaveReleaseKeystore=' "$HOME/.gradle/gradle.properties" 2>/dev/null || test -n "${WEAVE_RELEASE_KEYSTORE:-}" \
  || die "没找到签名配置（~/.gradle/gradle.properties 的 weaveReleaseKeystore 等四项）"
test -x "$BT/apksigner" && test -x "$BT/aapt2" || die "缺少 $BT"
command -v rg >/dev/null || die "缺少 rg（brew install ripgrep）"

# 1. tag：只从 main 上的合并提交打
git fetch origin main --tags
git merge-base --is-ancestor "$COMMIT" origin/main || die "$COMMIT 不在 origin/main 上"
git rev-parse -q --verify "refs/tags/$TAG" >/dev/null || git tag "$TAG" "$COMMIT"
test "$(git rev-parse "$TAG^{commit}")" = "$COMMIT" || die "本地 $TAG 指向的不是 $COMMIT"
git push origin "refs/tags/$TAG"

# 依赖没变，才能沿用 0.4.23 的许可证包
git diff --quiet "$PREV_COMMIT" "$COMMIT" -- app/gradle.lockfile core-lock.properties gradle \
  || die "依赖锁或内核锁相对 0.4.23 有变化，许可证包需要重新生成，不能沿用"

# 2. 签名打包（只打 ARM64）
START="$(git symbolic-ref -q --short HEAD || git rev-parse HEAD)"
trap 'git checkout -q "$START" 2>/dev/null || true' EXIT
git checkout -q --detach "$TAG"
bash tools/audit-local-release.sh
./gradlew :app:assembleRelease -PweaveArm64Only=true --no-daemon --no-configuration-cache
APK=app/build/outputs/apk/release/app-arm64-v8a-release.apk
test -f "$APK" || die "没有签名产物 $APK（若只有 *-unsigned.apk，说明签名配置没生效）"

# 3. 校验：与 0.4.23 同一张生产证书、包名与版本、内核
gh release download "$PREV_TAG" -R "$REPO" -D "$OUT" --clobber -p "$PREV_NAME" -p "$PREV_SRCZIP" -p "$PREV_NOTZIP"
certs() { "$BT/apksigner" verify --print-certs "$1" | grep 'certificate SHA-256 digest' | sort -u; }
PREV_CERT="$(certs "$OUT/$PREV_NAME")"; NEW_CERT="$(certs "$APK")" || die "APK 签名校验失败"
test -n "$NEW_CERT" && test "$NEW_CERT" = "$PREV_CERT" || die "签名证书与 0.4.23 不同：$NEW_CERT"
"$BT/aapt2" dump badging "$APK" | grep -qF "package: name='io.weave.client.next' versionCode='$BUILD' versionName='$VER'" \
  || die "包名或版本号不对"
lib() { unzip -p "$1" lib/arm64-v8a/libclash.so | shasum -a 256 | cut -d' ' -f1; }
test "$(lib "$APK")" = "$(lib "$OUT/$PREV_NAME")" \
  || echo "提醒：APK 里的 libclash.so 与 0.4.23 不一致（内核锁没变，可能是 NDK 裁剪差异），请确认后再公开"
cp "$APK" "$OUT/$NAME"
SHA="$(sha "$OUT/$NAME")"; echo "$SHA" > "$OUT/apk.sha256"
echo "APK 校验通过：$NEW_CERT，SHA-256 $SHA"

# 4. 源码包和许可证包：沿用 0.4.23 的结构，换成 0.4.24 的源码归档和版本信息
git archive --format=tar "$COMMIT" | gzip -n -9 > "$OUT/weave-source-$COMMIT.tar.gz"
python3 -I - "$OUT" "$COMMIT" "$(git rev-parse "$COMMIT^{tree}")" "$PREV_COMMIT" "$(git rev-parse "$PREV_COMMIT^{tree}")" <<'PY'
import zipfile, json, sys, time, copy
out, NEW_C, NEW_T, OLD_C, OLD_T = sys.argv[1:6]
OLD, NEW = 'Weave Android 0.4.23 / build 145', 'Weave Android 0.4.24 / build 146'
now = time.localtime()[:6]
def readme(b):
    s = b.decode()
    assert s.count(OLD) == 1 and OLD_C in s and OLD_T in s, 'Read-ME 格式和 0.4.23 不一样'
    s2 = s.replace(OLD, NEW).replace(OLD_C, NEW_C).replace(OLD_T, NEW_T)
    assert NEW_C in s2 and NEW_T in s2 and '0.4.23' not in s2 and OLD_C not in s2
    return s2.encode()
def sbom(b):
    s = b.decode(); assert json.loads(s)['metadata']['component']['version'] == '0.4.23'
    s2 = s.replace('"version": "0.4.23"', '"version": "0.4.24"', 1)
    assert json.loads(s2)['metadata']['component']['version'] == '0.4.24' and s2.count('0.4.23') == s.count('0.4.23') - 1
    return s2.encode()
def rebuild(src, dst, subst, files={}):
    zi = zipfile.ZipFile(src); zo = zipfile.ZipFile(dst, 'w', allowZip64=True); seen = set()
    for i in zi.infolist():
        if i.filename in subst:
            newname, fn = subst[i.filename]; seen.add(i.filename)
            data = fn(zi.read(i)) if fn else open(files[i.filename], 'rb').read()
            ni = zipfile.ZipInfo(newname, date_time=now); ni.compress_type = i.compress_type
            ni.external_attr = i.external_attr; ni.create_system = i.create_system
            zo.writestr(ni, data)
        else:
            zo.writestr(copy.copy(i), zi.read(i))
    zo.close(); assert seen == set(subst), f'{dst} 缺少 {set(subst) - seen}'
    assert zipfile.ZipFile(dst).testzip() is None
old_tgz = f'weave-source-{OLD_C}.tar.gz'
rebuild(f'{out}/Weave-Next-0.4.23-build145-ARM64-Corresponding-Source.zip', f'{out}/Weave-Next-0.4.24-build146-ARM64-Corresponding-Source.zip',
        {'Read-ME.txt': ('Read-ME.txt', readme), old_tgz: (f'weave-source-{NEW_C}.tar.gz', None)},
        {old_tgz: f'{out}/weave-source-{NEW_C}.tar.gz'})
rebuild(f'{out}/Weave-Next-0.4.23-build145-ARM64-Notices.zip', f'{out}/Weave-Next-0.4.24-build146-ARM64-Notices.zip',
        {'Read-ME.txt': ('Read-ME.txt', readme),
         'Weave-0.4.23-Core-ARM64.cdx.json': ('Weave-0.4.24-Core-ARM64.cdx.json', sbom),
         'Weave-0.4.23-Android-runtime.cdx.json': ('Weave-0.4.24-Android-runtime.cdx.json', sbom)})
print('源码包和许可证包已生成')
PY

# 5. 发布草稿（不公开）
cat > "$OUT/notes.md" <<MD
## 改动 / What's new

- 点击底栏非相邻页面时直接到达，不再经过中间页；相邻页面之间滑动更跟手。
- 新增「跟随系统外观」并设为默认，随手机的深浅色设置自动切换。所有深色主题都使用石墨质感。
- 订阅页支持下拉刷新。应用内提示统一为一种样式，界面文字不再小于 12sp。
- 平板和横屏下，内容和底栏限制最大宽度；底栏某个标签放不下时只截断它自己，不会把所有标签都隐藏。

- Tapping a non-adjacent tab in the bottom bar goes straight there instead of passing through the pages in between, and swiping between neighboring pages follows your finger more closely.
- A new Follow system appearance option, now the default, switches between light and dark with the phone's setting. Every dark theme uses the graphite finish.
- Pull to refresh on the Subscriptions page. Notices use one style across the app, and no interface text is smaller than 12sp.
- On tablets and in landscape, content and the bottom bar have a maximum width. A tab label that doesn't fit is shortened on its own instead of hiding every label.

## 安装与升级 / Installation and upgrade

- Android ARM64 · Android 8.0+ · Build $BUILD.
- 正式包沿用 v$PREV_VER 的生产证书，可从 v$PREV_VER 直接覆盖升级。
- The release uses the same production certificate as v$PREV_VER and installs as an in-place upgrade.
- APK SHA-256 \`$SHA\`
- Source commit \`$COMMIT\`
- 对应源码、第三方声明和 SBOM 随发布提供。 Corresponding source, third-party notices, and SBOMs are attached.
MD
grep -qF "$SHA" "$OUT/notes.md" && grep -qF "$COMMIT" "$OUT/notes.md" || die "发布说明里缺少 SHA-256 或提交"
gh release view "$TAG" -R "$REPO" >/dev/null 2>&1 && die "$TAG 的发布已存在，请先检查"
gh release create "$TAG" -R "$REPO" --draft --verify-tag --title "$TITLE" \
  --notes-file "$OUT/notes.md" "$OUT/$NAME" "$OUT/$SRCZIP" "$OUT/$NOTZIP"
echo "发布草稿已建好：$(gh release view "$TAG" -R "$REPO" --json url -q .url)"
echo "下一步：bash $0 publish   （读回草稿 APK 核对 SHA-256 后公开，公开后 0.4.23 用户会收到应用内更新）"
