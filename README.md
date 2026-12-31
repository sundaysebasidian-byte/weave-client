<p align="center">
  <img src="docs/images/weave-icon.webp" width="112" alt="Weave 应用图标">
</p>

<h1 align="center">Weave</h1>

<p align="center">Android、Windows 和 macOS 上的本地代理客户端</p>
<p align="center">A local-first proxy client for Android, Windows and macOS.</p>

<p align="center">
  <a href="https://sundaysebasidian-byte.github.io/weave-client/index.html">下载 / Download</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/features.html">功能 / Features</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/guide/">使用指南 / Guide</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/quality-log.html">更新记录 / Changelog</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/demo/">在线体验 / Demo</a>
</p>

## 下载

| 平台 | 系统要求 | 安装包 |
|---|---|---|
| [Android 正式版](https://sundaysebasidian-byte.github.io/weave-client/#get-android) | Android 8.0 及以上，ARM64 | 以 `arm64-v8a.apk` 结尾，安装后显示为 **Weave Next** |
| [Windows 正式版](https://sundaysebasidian-byte.github.io/weave-client/#get-windows) | Windows 10 22H2 或 Windows 11，x64 | 以 `x64-Setup.exe` 结尾 |
| [macOS 正式版](https://sundaysebasidian-byte.github.io/weave-client/#get-macos) | macOS 14 及以上，Apple Silicon | 以 `arm64.zip` 结尾，见 [安装与更新说明](macos/README.md) |

[官网下载页](https://sundaysebasidian-byte.github.io/weave-client/)给出每个平台的最新正式版，点按钮直接下载；历史版本见[所有版本](https://sundaysebasidian-byte.github.io/weave-client/releases.html)。各平台独立发版，版本号不必相同。安装前请对照 [GitHub 发布页](https://github.com/sundaysebasidian-byte/weave-client/releases)上的 SHA-256 核对安装包。

[iOS](ios/README.md) 仍在开发中，尚无正式安装包。

## 第一次连接

Weave 不提供节点或订阅。你可以先用[在线演示](https://sundaysebasidian-byte.github.io/weave-client/demo/)试选节点和切换页面。演示使用示例数据，不会建立 VPN 或检测你的网络。

1. **导入自己的配置。** 在「订阅」中添加链接、扫码或选择文件。支持 Clash/Mihomo YAML、JSON 和常见 URI/Base64；其他客户端的专有备份不一定兼容。
2. **选择出口。** 选中订阅，使用自动选择或指定节点。在「分流」中可以为不同应用单独指定出口、直连或阻止。
3. **连接。** Android 首次连接时需要确认系统 VPN 授权。Windows 可以使用系统代理或 TUN；只有遵循系统代理设置的应用才会走系统代理。TUN 需要安装包配置的系统服务，日常使用无需以管理员身份运行 Weave。

### 更新与迁移

- **Android**：在「设置 → 关于 → 应用更新」检查新版。若手机上装的是旧包名的 Weave，安装 Weave Next 不会覆盖它。先从旧应用导出加密备份，再到新应用恢复并核对，确认无误后再移除旧版。[迁移步骤](docs/ANDROID_PACKAGE_MIGRATION.md)
- **Windows**：在「设置」中检查更新。旧预览版没有正式版更新密钥，首次升级请手动下载并运行安装包。[安装与升级](windows/README.md)
- 两端都可以关闭自动检查，安装更新前需要你确认。

## 配置与互传

- **分流**：例如让浏览器使用指定节点，下载工具直连。订阅更新后，请检查常用的固定节点是否仍然可用。
- **热点直连**（Android 13+）：其他设备连上手机热点就经过 Weave，不用装软件或填代理。需要 Shizuku 或 root 授权，在「设置 → Weave Share」中打开。
- **局域网互传**：在同一局域网内勾选订阅，生成一次性二维码或链接，接收端核对六位确认码后导入。链接中含有解密密钥，请勿公开转发或截图。[互传说明](docs/LAN_TRANSFER_PROTOCOL.md)
- **网络检测**：查看出口 IP、延迟和常用站点的访问结果。HTTP 探测失败率不是网络丢包率，网页能打开也不代表账号或流媒体可用。

### Android 使用提示

- 路由器启用 Clash fake-IP 时，可以用 HTTPS 域名链接导入和更新订阅。
- 在订阅列表查看余量，为每个来源选择更新间隔和隐藏词。换址后检查匹配的节点，必要时回退最近一次更新。固定出口可另选备用节点，自动切换需单独开启。
- 在实时连接或网络记录中点按目标创建分流规则。在网络场景中可以只改 15 分钟、1 小时或直到午夜。遇到公共 Wi-Fi 认证，先从首页打开系统登录页。
- 在连接守护中开启可信 Wi-Fi 暂停前，请确认能接受流量直连。始终开启 VPN 时此功能停用。定时断开可从首页和通知取消。
- 在流量记录里选择保留时间，按需开启节点统计。导出 CSV 前核对预览中的去向、规则类别或节点名称。日志页可单独导出脱敏事件。

### Android 与 Tasker

在设置的 Tasker 页面，为要控制 VPN 的应用单独授权，复制控制地址。重启设备后需重新授权。在同一页关闭授权即可撤销。只读状态授权不能执行命令。首次连接需先在 Weave 内完成 VPN 授权。

在 Tasker 的 Java Function 中，通过 Context 的 `getContentResolver()` 取得 ContentResolver。用 `Uri.parse` 解析复制的地址，在后台调用 `call(uri, method, arg, null)`，从返回的 Bundle 读取 `getString("result")`。没有授权时 Android 会拒绝访问。

| method | arg | 返回值 |
|---|---|---|
| `connect`、`disconnect` | `null` | `accepted` 表示已请求，实际连接状态另查。可能返回 `consent_required`、`disconnected` 或 `always_on` |
| `exit` | 从页面复制的节点或策略组标识 | `saved` 表示已保存默认出口。无效或已删除的目标返回 `invalid_target` 或 `unknown_exit` |
| `refresh` | `null` | `queued` 表示已排队更新启用的远程订阅。调度失败返回 `schedule_failed` |
| `refreshResult` | `null` | 当前应用最近一次更新的状态，包括 `idle`、`queued`、`updated`、`no_sources`、`review_required` 和 `failed` |

其他错误包括 `invalid_arguments`、`unknown_command`、`busy`、`denied` 和 `unavailable`。系统可能限制后台启动 VPN。

Android 界面支持简体中文、繁體中文、English、日本語、Français、Deutsch、Español、한국어、Русский、العربية 和 हिन्दी。

![Weave 主题配色示意图](docs/images/themes.png)

*配色示意，非实机截图。不同平台的主题和布局有所区别。*

## 隐私与反馈

Weave 不要求注册账号，不运营代理中继，也不收集遥测数据。订阅在本机加密保存；启用 WebDAV 同步时，加密备份还会传到你指定的服务器。更新检查会访问 GitHub；订阅、代理节点、DNS 解析和网络检测等服务仍会收到处理请求所需的信息。本地优先不等于匿名。

[中文隐私说明](PRIVACY.zh-CN.md) · [Privacy policy](PRIVACY.md) · [网络端点清单](docs/NETWORK_ENDPOINT_INVENTORY.md)

普通问题请提交到 [Issues](https://github.com/sundaysebasidian-byte/weave-client/issues)，注明平台、版本和复现步骤。请先遮住截图和日志里的订阅地址、二维码、IP、账号与凭据。安全漏洞请按[安全政策](SECURITY.md)私下报告。

## 宣传片

[![Weave 宣传片封面 · 点击打开 MP4](docs/media/weave-original-cg-poster.png)](https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/main/docs/media/weave-original-cg.mp4)

20 秒，1920 × 1080。历史品牌宣传素材，包含风格示意，不代表当前界面。[素材版本与校验值](docs/media/PROVENANCE.json)。

## 构建与参与

| 内容 | 文档 |
|---|---|
| Android 构建 | [docs/BUILD_ANDROID.md](docs/BUILD_ANDROID.md) |
| Windows / macOS / iOS | [windows](windows/README.md) · [macos](macos/README.md) · [ios](ios/README.md) |
| 内核升级与订阅格式 | [docs/CORE_AND_SUBSCRIPTIONS.md](docs/CORE_AND_SUBSCRIPTIONS.md) |
| 架构 | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| 发布流程 | [docs/RELEASING.md](docs/RELEASING.md) |
| 贡献指南 | [CONTRIBUTING.md](CONTRIBUTING.md) |
| 更新记录 | [在线更新记录](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html) · [CHANGELOG.md](CHANGELOG.md) |
| 第三方说明 | [THIRD_PARTY.md](THIRD_PARTY.md) |

基于 CMFA / Mihomo，感谢上游与所有开源贡献者。Weave 与 CMFA、Karing 等项目没有官方关联。

## 许可证

采用 [GPL-3.0-or-later](LICENSE) 许可证。分发时须保留对应版本的完整源码和第三方通知，GitHub 自动生成的源码 ZIP 不能替代完整对应源码包。
