<p align="center">
  <img src="docs/images/weave-icon.webp" width="112" alt="Weave 应用图标">
</p>

<h1 align="center">Weave</h1>

<p align="center">让代理更好看，也更好用。</p>
<p align="center">A local-first proxy client for Android and Windows.</p>

<p align="center">
  <a href="https://github.com/sundaysebasidian-byte/weave-client/releases/latest"><img alt="Android release" src="https://img.shields.io/github/v/release/sundaysebasidian-byte/weave-client?filter=weave-next-v*&amp;label=Android&amp;color=2f855a"></a>
  <a href="https://github.com/sundaysebasidian-byte/weave-client/releases?q=windows-v&amp;expanded=true"><img alt="Windows release" src="https://img.shields.io/github/v/release/sundaysebasidian-byte/weave-client?filter=windows-v*&amp;label=Windows&amp;color=2b6cb0"></a>
  <a href="LICENSE"><img alt="License: GPL-3.0-or-later" src="https://img.shields.io/badge/license-GPL--3.0--or--later-555"></a>
</p>

<p align="center">
  <a href="#下载">下载 / Download</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/demo/">在线体验 / Demo</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/guide/">使用指南 / Guide</a> ·
  <a href="https://sundaysebasidian-byte.github.io/weave-client/quality-log.html">更新记录 / Changelog</a> ·
  <a href="PRIVACY.zh-CN.md">隐私说明 / Privacy</a> ·
  <a href="https://github.com/sundaysebasidian-byte/weave-client/issues">反馈问题 / Issues</a>
</p>

![Weave 八种主题配色展示](docs/images/themes.png)

*配色展示图，非实机截图。四种极简、四种艺术风；素纸主题采用平整设计。*

## 下载

各平台独立发布、独立编号，不会同时更新。每个平台只看自己的最新版即可。

| 平台 | 要求 | 状态 | 获取方式 |
|---|---|---|---|
| **Android**（应用名 Weave Next） | Android 8.0+，ARM64 | 正式版 | [最新 Android 版](https://github.com/sundaysebasidian-byte/weave-client/releases/latest) · 文件名 `Weave-Next-<版本>-build<构建号>-arm64-v8a.apk` |
| **Windows** | Windows 10 22H2 / 11，x64 | 正式版 | [Windows 发布列表](https://github.com/sundaysebasidian-byte/weave-client/releases?q=windows-v&expanded=true) · 文件名 `Weave-Windows-<版本>-x64-Setup.exe` |
| macOS | macOS 14+，Apple Silicon | 开发中，暂无安装包 | [从源码构建](macos/README.md) |
| iOS | iOS 17+ | 开发中，暂无安装包 | [从源码构建](ios/README.md) |

- 发布标签按平台区分：Android 为 `weave-next-vX.Y.Z`，Windows 为 `windows-vX.Y.Z`。GitHub 的「Latest」标记始终留给 Android。
- 安装前请核对发布页上的 SHA-256。Android 0.4.17 起，每个正式版都附带对应源码包和第三方声明。
- 应用内更新只会查找本平台的发布：Android 在「设置 → 关于 → 应用更新」，Windows 在设置页。下载和安装都需要你确认，自动检查可以关闭。
- 发布流程与命名规则见 [docs/RELEASING.md](docs/RELEASING.md)。

## 简洁，不简单

- **八种主题，赏心悦目。** 清爽极简与莫奈灵感艺术配色，搭配 Liquid Glass 风格的通透层次。喜欢克制，也有轻巧的黑白素纸。
- **图形化分流，一眼看懂。** 先选应用，再选订阅和节点；代理、直连或阻止，去向清楚，上手简单。
- **本地优先，隐私自主。** 无 Weave 账号、云端后台或遥测上报。订阅与凭据在本机加密保存；自选第三方服务仍会接收完成请求所需的信息。
- **网络与隐私检测，一个入口。** 查看出口 IP、连接延迟、探测失败率及常用网站可达性，检查 WebRTC 与浏览器身份暴露；明确区分检测证据、未知项和外部核验。
- **迁移方便，分享可控。** 支持 CMFA、Clash、Karing 等客户端的兼容文件、链接和二维码导入；Weave Share 局域网分享时，自选要分享的订阅和出口。
- **持续维护，定期迭代。** 通过 GitHub 发布更新，应用内可检查新版本，由你决定何时升级。

Android 界面支持简体中文、繁體中文、English、日本語、Français、Deutsch、Español、한국어、Русский、العربية 和 हिन्दी。

[打开交互体验页](https://sundaysebasidian-byte.github.io/weave-client/demo/)，选择节点、模拟连接，再切换底部标签查看检测与记录。所有数据均为本地示例，不会建立 VPN，也不会检测你的网络。

## 开始使用（Android）

1. 从[最新 Android 版](https://github.com/sundaysebasidian-byte/weave-client/releases/latest)下载 ARM64 APK，核对 SHA-256 后安装。
2. 导入你已有的订阅，选择订阅与节点。
3. 按需设置应用分流，确认系统 VPN 授权后连接。

Weave 不提供、销售或推荐节点。支持 Clash/Mihomo YAML、JSON、URI/Base64，以及兼容的 sing-box / 基础 V2Ray 配置；不代表支持所有客户端的专有备份或全部配置扩展，也不会读取其他应用的私有数据。

**从旧版迁移。** Weave Next（包名不同）与 0.4.0-rc4 及更早的 Weave 可以同时安装，不会互相覆盖。先在旧版导出加密备份，在 Weave Next 导入并核对，再决定是否移除旧版。见[迁移和更新指南](docs/ANDROID_PACKAGE_MIGRATION.md)。

Windows 的安装、升级和 TUN 服务说明见 [windows/README.md](windows/README.md)。

## 隐私，说清楚

本地优先不等于绝对匿名。订阅、代理节点、DNS 和检测服务由第三方提供，仍可能看到完成请求所需的信息；主动检测也会连接相应服务。HTTP 探测失败率不等于底层数据包丢失，网站可达不等于账号或流媒体解锁。DNS 泄漏需结合独立服务核验，不用一个“安全分数”代替证据。

了解[隐私说明（简体中文）](PRIVACY.zh-CN.md)、[英文隐私说明](PRIVACY.md)、[端点清单](docs/NETWORK_ENDPOINT_INVENTORY.md)与[安全反馈方式](SECURITY.md)。

## 宣传片

[![Weave 宣传片封面 · 点击打开 MP4](docs/media/weave-original-cg-poster.png)](https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/main/docs/media/weave-original-cg.mp4)

20 秒，1920 × 1080。历史品牌宣传素材，包含风格示意，不代表当前界面。[素材版本与校验值](docs/media/PROVENANCE.json)。

## 构建与参与

| 内容 | 文档 |
|---|---|
| Android 构建 | [docs/BUILD_ANDROID.md](docs/BUILD_ANDROID.md) |
| Windows / macOS / iOS | [windows](windows/README.md) · [macos](macos/README.md) · [ios](ios/README.md) |
| 架构 | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| 发布流程 | [docs/RELEASING.md](docs/RELEASING.md) |
| 贡献指南 | [CONTRIBUTING.md](CONTRIBUTING.md) |
| 更新记录 | [在线更新记录](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html) · [CHANGELOG.md](CHANGELOG.md) |
| 第三方说明 | [THIRD_PARTY.md](THIRD_PARTY.md) |

欢迎通过 [Issues](https://github.com/sundaysebasidian-byte/weave-client/issues) 提交问题与建议。请先删除日志和截图中的订阅地址、密码、IP 与其他私人信息。

基于 CMFA / Mihomo，感谢上游与所有开源贡献者。Weave 与 CMFA、Karing 等项目没有官方关联。

## 许可证

采用 [GPL-3.0-or-later](LICENSE) 许可证。分发时须保留对应版本的完整源码和第三方通知，GitHub 自动生成的源码 ZIP 不能替代完整对应源码包。
