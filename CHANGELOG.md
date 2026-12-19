# Changelog

每个版本的完整双语说明在 [在线更新记录](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html) 和对应的 GitHub 发布页。本文件是按平台整理的版本索引。

- 各平台独立编号、独立发布：Android 标签 `weave-next-vX.Y.Z`，Windows 标签 `windows-vX.Y.Z`。规则见 [docs/RELEASING.md](docs/RELEASING.md)。
- 日期为 GitHub 发布时间，按北京时间（UTC+8）记。
- v1.0.0 之前仍可能出现存储或配置格式的不兼容变更，届时会在对应版本说明中写明迁移方式。
- v0.4.0-rc4 之前的逐条记录保留在 [docs/archive/CHANGELOG-legacy.md](docs/archive/CHANGELOG-legacy.md)。

## Android（Weave Next）

ARM64，Android 8.0+。v0.4.0-rc5 起改用新包名 Weave Next，可与旧版并存；v0.4.0-rc4 及更早为旧包名 Weave 的预览版。

| 版本 | 日期 | 主要变化 |
|---|---|---|
| [v0.5.9](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.9) | 2026-12-19 | 可从连接记录模拟分流，跨搜索批量选择应用。修复了重载失败后已删除的代理可能重新出现的问题。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-9-notes) |
| [v0.5.8](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.8) | 2026-12-19 | 改善双色应用图标和筛选位置，修复部分连接恢复问题和原生库识别。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-8-notes) |
| [v0.5.7](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.7) | 2026-12-18 | 分流图标更清楚，流量环跟随实际流量，共享设备状态显示更可靠。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-7-notes) |
| [v0.5.6](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.6) | 2026-12-17 | 连接页复用墨迹几何，修复首帧闪线，减少节点搜索回删时的重复筛选，统一路由校验。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-6-notes) |
| [v0.5.5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.5) | 2026-12-17 | 连接页新增墨迹动效，改进断连反馈、设置位置保留与导入取消。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-5-notes) |
| [v0.5.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.4) | 2026-12-16 | 节点与应用搜索提速，订阅详情编辑和导入更稳定，同一 Wi-Fi 计费状态变化后重新匹配网络场景。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-4-notes) |
| [v0.5.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.3) | 2026-12-15 | 连接守护整合系统状态、厂商后台设置与中断原因。符合条件的覆盖升级会尝试重连，熄屏和内存压力下减少非必要工作。 |
| [v0.5.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.2) | 2026-12-15 | 修复部分后台切换 Wi-Fi 与移动数据后无法自动恢复的问题，并改善从最近任务划掉界面后的连接保留。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-2-notes) |
| [v0.5.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.1) | 2026-12-15 | 冷启动过渡、深色开屏白闪修复、节点名称辨识及首页标签生成优化。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-1-notes) |
| [v0.5.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.0) | 2026-12-15 | 按网络切换策略、节点实测推荐、应用批量分流、Clash 路由导入、WebDAV 加密同步、手动节点、DNS 观察、用量月历及 Android TV 支持。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-0-notes) |
| [v0.4.28](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.28) | 2026-12-14 | 设置横滑翻页、紧凑布局、八款线条主题预览和动态流量环 |
| [v0.4.27](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.27) | 2026-12-14 | 本次连接流量环、按去向筛选分流规则、订阅节点预览和设置分类快切 |
| [v0.4.26](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.26) | 2026-12-13 | 日志、流量面板与本地搜索 |
| [v0.4.25](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.25) | 2026-12-12 | 界面交互、横屏大字和导入保留 |
| [v0.4.24](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.24) | 2026-12-12 | 跟随系统外观、跳页直达与下拉刷新 |
| [v0.4.23](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.23) | 2026-12-11 | 下载进度与取消 |
| [v0.4.22](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.22) | 2026-12-11 | 更新发现与诊断恢复 |
| [v0.4.21](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.21) | 2026-12-11 | 设置和订阅更好找 |
| [v0.4.20](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.20) | 2026-12-10 | 搜索、日志和多语言界面更快 |
| [v0.4.19](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.19) | 2026-12-10 | 深色模式质感精修 |
| [v0.4.18](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.18) | 2026-12-09 | 设置入口更清楚，版本与许可集中查看 |
| [v0.4.17](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.17) | 2026-12-08 | 石墨深色主题与更快的固定策略组 |
| [v0.4.16](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.16) | 2026-12-08 | 切换网络更稳，大列表更好用 |
| [v0.4.15](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.15) | 2026-12-07 | 连接切换更稳，日常操作更轻 |
| [v0.4.14](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.14) | 2026-12-06 | 更顺畅的设置与更清楚的网络检测 |
| [v0.4.13](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.13) | 2026-12-06 | 设置快捷入口与更准确的隐私检测 |
| [v0.4.12](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.12) | 2026-12-06 | 设置和连接更清楚 |
| [v0.4.11](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.11) | 2026-12-05 | 五个工具页更易读 |
| [v0.4.10](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.10) | 2026-12-05 | 安装更直接，备份更稳 |
| [v0.4.9](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.9) | 2026-12-04 | 诊断证据与连接恢复 |
| [v0.4.8](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.8) | 2026-12-04 | 连接切换、热点配对与本地记录 |
| [v0.4.7](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.7) | 2026-12-04 | 剪贴板反馈与备份优化 |
| [v0.4.6](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.6) | 2026-12-03 | 滑动交互与本地流量历史 |
| [v0.4.5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.5) | 2026-12-03 | 滑动高刷新适配与备份改进 |
| [v0.4.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.4) | 2026-12-02 | 加快大订阅导入与节点列表 |
| [v0.4.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.3) | 2026-12-02 | 连接提示与订阅导入 |
| [v0.4.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.2) | 2026-12-01 | 网络与隐私检测、分流和 Weave Share |
| [v0.4.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.1) | 2026-12-01 | 路由草稿、流量历史与订阅导入 |
| [v0.4.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0) | 2026-11-30 | 离线路由审查与本机网络诊断 |
| [v0.4.0-rc15](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc15) | 2026-11-30 | 路由方案与订阅恢复 |
| [v0.4.0-rc14](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc14) | 2026-11-30 | 订阅刷新与连接恢复 |
| [v0.4.0-rc13](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc13) | 2026-11-29 | 订阅导入与诊断 |
| [v0.4.0-rc12](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc12) | 2026-11-29 | 局域网共享、多跳与 DNS |
| [v0.4.0-rc11](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc11) | 2026-11-28 | 连接恢复与网络诊断 |
| [v0.4.0-rc10](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc10) | 2026-11-27 | 首页与连接动效 |
| [v0.4.0-rc7](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc7) | 2026-11-26 | 应用内安装更新 |
| [v0.4.0-rc6](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc6) | 2026-11-26 | 滑动切页与模式切换 |
| [v0.4.0-rc5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.4.0-rc5) | 2026-11-23 | 迁移到 Weave Next |
| [v0.4.0-rc4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.4.0-rc4) | 2026-10-05 | 更新前预览节点变化 |
| [v0.4.0-experience-preview5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.4.0-experience-preview5) | 2026-10-04 | 订阅搜索与重试 |
| [v0.4.0-alpha1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.4.0-alpha1) | 2026-09-29 | 独立内核进程与策略组 |
| [v0.3.0-alpha83](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.3.0-alpha83) | 2026-09-23 | 网络诊断与脱敏摘要 |
| [v0.3.0-alpha77](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.3.0-alpha77) | 2026-09-15 | 主题、分流与配置导入 |
| [v0.3.0-alpha60](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.3.0-alpha60) | 2026-08-21 | 按应用分流与本地存储 |
| [v0.3.0-alpha50](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/v0.3.0-alpha50) | 2026-08-16 | Android 开发预览 |

## Windows

x64，Windows 10 22H2 / 11。v0.5.0 系列的候选版为未签名预览版，v0.5.1 起为正式版并支持应用内更新。

| 版本 | 日期 | 主要变化 |
|---|---|---|
| [v0.5.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.1) | 2026-12-06 | Windows 首个稳定版 |
| [v0.5.0-rc2.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.0-rc2.1) | 2026-11-06 | 连接兼容与窗口响应 |
| [v0.5.0-rc2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.0-rc2) | 2026-11-05 | 安装位置与连接反馈 |
| [v0.5.0-rc1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.0-rc1) | 2026-11-05 | 新的 Windows 仪表盘 |

## macOS / iOS

源码在 [macos](macos/README.md) 和 [ios](ios/README.md) 目录中开发，尚未发布安装包。
