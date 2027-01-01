# 发布流程

Weave 各平台共用一个仓库，独立编号和发布。用户看到的版本号统一写成 `vX.Y.Z`，候选版保留 `-rcN` 后缀。不同平台的同一版本号不代表相同的功能或发布日期。

## 发布渠道

| 平台 | 标签 | 发布标题 | 安装包文件名 | GitHub「Latest」 | 应用内更新如何找到它 |
|---|---|---|---|---|---|
| Android（Weave Next） | `weave-next-vX.Y.Z` | `Weave Next for Android vX.Y.Z` | `Weave-Next-X.Y.Z-buildN-arm64-v8a.apk` | 是 | 读取发布列表，只接受 `weave-next-v` 前缀、带 ARM64 APK 的公开发布（`NextRelease.PREFIX`） |
| Windows | `windows-vX.Y.Z` | `Weave for Windows vX.Y.Z` | `Weave-Windows-X.Y.Z-x64-Setup.exe` | 否 | 0.5.16 起读取 `windows-feed` 分支上已签名的 `stable-v2.txt`（更早版本读 main 上冻结在 0.5.16 的 `windows/releases/stable.txt`），再按固定地址下载该标签的安装包（`WindowsUpdate.cs`） |
| macOS | `macos-vX.Y.Z` | `Weave for macOS vX.Y.Z` | `Weave-macOS-X.Y.Z-arm64.zip`（附 `.sha256`） | 否 | 读取发布列表，只接受 `macos-v` 前缀的正式发布，下载后核对大小、SHA-256 和签名证书（`AppUpdater`） |
| iOS | 预留 `ios-vX.Y.Z` | `Weave for iOS vX.Y.Z` | 待定 | 否 | 尚未发布 |

预发布版在版本号后加 `-rcN`（例如 `weave-next-v0.5.0-rc1`、`windows-v0.6.0-rc1`），标题末尾加「· 预发布」，并勾选 GitHub 的 *Pre-release*。

### 为什么这样分

- **一个发布只属于一个平台。** 不把多个平台的安装包塞进同一个发布：各平台节奏不同，合并发布会出现「Windows 资产停在旧版、Android 已经更新」的混乱，也无法给单个平台写清楚更新说明。
- **标签前缀就是渠道。** 已安装的 Android 和 Windows 客户端靠标签前缀和固定文件名找更新，**不能改名或移动已有标签**，否则旧版本的用户会收不到更新。新平台从第一版起就用自己的前缀。
- **「Latest」只给 Android。** GitHub 只有一个 `releases/latest`，不少用户和旧链接把它当作 Android 下载入口。发布 Windows（以及以后的 macOS、iOS）时必须关闭「Set as the latest release」。README 的下载链接指向官网下载页，它按标签前缀给出各平台的最新正式版，发版后 README 不用改。

## 版本号

- 每个平台独立使用 `主版本.次版本.修订号`。修复与小改进加修订号，较大的功能或存储格式变化加次版本号。v1.0.0 之前允许不兼容变更，但必须在说明里写明迁移方式。
- 发布标题、更新说明和版本索引使用带 `v` 的版本号，不附加构建号。标签、安装包文件名和签名更新源仍按各平台的格式生成。
- Android 的 `versionCode` 必须递增，保留在 APK 文件名中供更新检查使用。`versionName` 是去掉 `weave-next-v` 前缀的版本号（如 `0.5.2`）。两者都在 `app/build.gradle.kts`。
- Windows 的版本在 `windows/src/Weave.Windows/Weave.Windows.csproj`、安装器脚本、`windows/RELEASE` 和更新清单中必须一致。

## 发布说明模板

所有平台的正式版和候选版都面向使用者写。GitHub Release 和官网更新记录共用同一份中英文条目，中文在前。版本索引只摘录最重要的变化。

- 只写改进和修复。新增功能归入改进。每条一句，点明使用场景和结果，沿用界面里的名称。空分组省略。
- 性能分组只用「性能改进」和「Performance improvements」。有可复现的收益就写清具体操作、提升幅度、前后值和单位。保留影响理解的场景和样本规模，设备、系统版本和构建类型留在测量记录中。局部结果只描述该操作。没有可比数据时只写具体变化。
- 更新记录不放安装升级、迁移回退、验证范围、用例数、豁免、构建过程、校验值、提交号或附件清单。操作说明放使用指南，发布证据与限制保留在 PR、验收记录或发布附件中，照常执行发布检查。

```markdown
## 改进

- 分流时可跨多次搜索选择应用，一次最多保存 128 个。

## 修复

- 修复了重载失败后已删除的代理可能重新出现的问题。

## Improvements

- Select apps across searches and save up to 128 at once.

## Fixes

- Fixed a bug that could bring back a deleted proxy after a failed reload.
```

## Android 发布步骤

1. 在 PR 中更新 `versionName` / `versionCode`。[发布门槛](#发布门槛)全部满足后合并到 main。
2. 在持有生产签名密钥的电脑上，从 main 上该合并提交打标签 `weave-next-vX.Y.Z` 并推送。
3. 构建、签名，并运行 `bash tools/audit-local-release.sh`。生成对应源码包和第三方声明包。
4. 用 `gh release create <tag> --draft --verify-tag --title "Weave Next for Android vX.Y.Z"` 建草稿，上传 APK、`…-ARM64-Corresponding-Source.zip`、`…-ARM64-Notices.zip`，按模板写说明。
5. 下载草稿中的 APK 重新核对 SHA-256，再公开（`gh release edit <tag> --draft=false --latest`）。公开后旧版用户会收到应用内更新。
6. 在 `gh-pages` 分支的 `quality-log.html` 顶部新增一条 `data-tab="android"` 的条目（见下文）。正式版需同步更新页顶的默认提示和跳转锚点，再运行 `tools/pages/update-site.sh <gh-pages 检出目录>` 重新生成下载页（版本号、下载地址和发布页链接都来自 GitHub 发布，不再手改 `index.html`），三个文件一起提交。

### 发布门槛

合并和公开前必须全部通过：

- GitHub 上的 `linux-build`、`audit` 和 `dependency-review`。
- 本机 `weave-ui` 模拟器上的完整设备测试，用要发布的应用代码运行。先卸载模拟器里已有的 Weave，再构建 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest`，然后运行：

  ```bash
  WEAVE_ISOLATED_EMULATOR=1 WEAVE_TEST_ADB_PORT=5037 bash tools/test-android-storage.sh emulator-5554
  ```

  把通过项数、系统版本和提交号写进 PR。测试之后应用代码有改动就重跑，只改文档不用。

GitHub 的 `storage-on-disposable-emulator` 不阻塞合并和发布，只作事后复查。发布后查看 main 上该次运行的结果；失败时先看日志，确认是运行环境问题还是应用缺陷，应用缺陷按修复版处理。如果合并前它已经失败，先查清原因再发布。

### 本地回收

正式签名或长时间验收前后运行 `bash tools/cleanup-local-artifacts.sh`。它只删除本地可重建的 Gradle 输出、临时发布副本、旧模拟器副本和构建日志，不触碰源码、Git、签名托管目录或 GitHub 已发布资产。发布脚本应把它放在结束清理步骤，避免下一轮继承上一轮的 APK、模拟器快照和失败日志。

本机 UI 验收只使用名为 `weave-ui` 的 Android 36 ARM64 AVD。启动时使用 `bash tools/run-weave-ui-emulator.sh`，它固定采用软件渲染并以前台进程运行，结束测试即 `Ctrl-C`，不会留下多个后台模拟器。当前配置为 1536 MB RAM 和 2 GB 数据盘，避免宿主机为多套 2 GB/6 GB guest 同时分配内存。

日常改动使用 `bash tools/fast-android-ui-check.sh`。它在模拟器在线时用一次 Gradle 调用复用 Daemon、configuration cache 和构建缓存，只编译受影响任务，随后运行单测和 17 个关键 UI 用例。快速检查不能替代[发布门槛](#发布门槛)里的完整设备测试和发布审计。

## macOS 发布步骤

1. 在 PR 中改 `macos/Resources/Info.plist` 的 `CFBundleShortVersionString`（`CFBundleVersion` 递增），把同一版本号写进 `macos/RELEASE`，按模板写 `macos/release-notes/X.Y.Z.md`。
2. 必需检查和 `macOS integrity` 通过后合并到 main。`macOS release` 工作流随即测试、签名并发布，不占用「Latest」。同一版本号已发布过则跳过。
3. 在 `quality-log.html` 新增一条 `data-tab="macos"` 的条目，运行 `tools/pages/update-site.sh <gh-pages 检出目录>` 重新生成下载页。

签名用固定的自签名证书「Weave Mac Release」，私钥在 GitHub 的 `mac-release` 环境里（只允许 main 使用）。应用内更新和 TUN 服务都认这张证书，换证书会让已安装的版本无法自动更新，所以不要重新生成。应用没有经过 Apple 公证，首次打开方法见 [macOS 说明](../macos/README.md)。

## Windows 发布步骤

签名、生成更新源和端到端验证的细节见 [windows/releases/README.md](../windows/releases/README.md)。与渠道有关的要点：

1. 版本号、`windows/release-notes/X.Y.Z.md` 和 `windows/RELEASE` 在同一个 PR 里更新。合并后由 `windows-release.yml` 在「Windows preview」通过后签名并发布，只认仓库所有者推到 main 的提交。
2. 工作流以 `--latest=false` 发布 `windows-vX.Y.Z`，安装包文件名固定为 `Weave-Windows-X.Y.Z-x64-Setup.exe`（客户端按此拼下载地址）。
3. 工作流读回并核对公开资产的哈希之后，才把 `stable-v2.txt` 写到 `windows-feed` 分支。
4. 在 `quality-log.html` 新增一条 `data-tab="windows"` 的条目，运行 `tools/pages/update-site.sh <gh-pages 检出目录>` 重新生成下载页，并确认 [Windows 安装说明](../windows/README.md) 的发布列表入口仍可用。

## 更新记录页

在线更新记录在 `gh-pages` 分支的 `quality-log.html`，按平台分标签页。每个发布对应一个 `<article>`：

- `id`：Android 用 `v0-4-23` 形式，Windows 用 `win-v0-5-1` 形式；`data-tab` 写平台。
- 标题链接显示完整版本号（如 `v0.5.0-rc1`），`data-release` 指向该版本的发布页，`<time>` 写发布日期（北京时间，UTC+8）。Android 的 `data-build` 仅供搜索，不在页面或导出的 Markdown 中显示。
- 按上面的模板复用 GitHub 发布说明中的改进和修复，逐条核对中英文数字与单位。网站（体验页、使用指南）的更新不写进应用版本条目。
- 页面脚本会根据条目自动生成统计、目录和「最新」标记，不需要手工维护。

同时在 [CHANGELOG.md](../CHANGELOG.md) 对应平台的表格顶部加一行。

## 下载页

`gh-pages` 上的 `features.html`（功能）、`index.html`（下载）和 `releases.html`（所有版本）由 [tools/pages/](../tools/pages/) 根据 GitHub 上已公开的发布生成，不要手工修改：

- 下载页给每个平台的最新正式版（不含候选版和草稿），按钮直接下载安装包；所有版本页列出每个版本的安装包，版本号链接到更新记录里的同名条目。
- 每个平台各自取最新正式版，不依赖 GitHub 仓库唯一的「Latest」标记，所以 Windows 发布关闭 Latest 不影响它出现在下载页。
- 发布转正式、更新记录条目加好之后运行 `tools/pages/update-site.sh <gh-pages 检出目录>`。它会同步四页的顶部导航，并列出更新记录里找不到条目的版本。
- 改样式改 `tools/pages/pages.css`，改交互改 `pages.js`；颜色、字体和页头沿用 `quality-log.html`。改完运行 `python3 tools/test-site-pages.py`。
- 功能页的文字在 `tools/pages/features.html`，样式和动效在 `features.css`、`features.js`。新功能正式发布后再加，文案以更新记录为准。

## 发布后检查

- 发布页标题、标签、资产名符合上表；只有 Android 发布带「Latest」。
- README 的下载链接指向正确平台；`releases/latest` 仍指向 Android 正式版。官网下载页每个平台显示的版本和安装包与该平台最新正式版一致，所有版本页里的新版本号能跳到更新记录里的对应条目。
- 上一版客户端能在应用内发现并安装更新。
- 完整发布前检查清单见 [OPEN_SOURCE_RELEASE_CHECKLIST.md](OPEN_SOURCE_RELEASE_CHECKLIST.md)。
