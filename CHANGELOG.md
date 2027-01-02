# Changelog

每个版本的完整双语说明在 [在线更新记录](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html) 和对应的 GitHub 发布页。本文件是按平台整理的版本索引。

- 各平台独立编号、独立发布：Android 标签 `weave-next-vX.Y.Z`，Windows 标签 `windows-vX.Y.Z`，macOS 标签 `macos-vX.Y.Z`。规则见 [docs/RELEASING.md](docs/RELEASING.md)。
- 日期为 GitHub 发布时间，按北京时间（UTC+8）记。
- v1.0.0 之前仍可能出现存储或配置格式的不兼容变更，届时会在对应版本说明中写明迁移方式。
- v0.4.0-rc4 之前的逐条记录保留在 [docs/archive/CHANGELOG-legacy.md](docs/archive/CHANGELOG-legacy.md)。

## Android（Weave Next）

ARM64，Android 8.0+。v0.4.0-rc5 起改用新包名 Weave Next，可与旧版并存；v0.4.0-rc4 及更早为旧包名 Weave 的预览版。

| 版本 | 日期 | 主要变化 |
|---|---|---|
| [v0.8.42](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.42) | 2026-12-31 | 设置的帮助分类新增官方更新主页入口；已验收的同一 Android 源码合并后复用真实云端验收证明 |
| [v0.8.41](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.41) | 2026-12-31 | 节点详情、空白页、路由优先级和订阅用量换成一笔图形的版式，交换配色和 IP 协议面板小修 |
| [v0.8.40](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.40) | 2026-12-31 | 改善订阅、控制、诊断与隐私边界；减少流量、线路冲突、节点目录和导入处理负担；新增十项可核验的界面信息与操作；连接按钮无障碍动作随实际状态更新 |
| [v0.8.39](docs/releases/weave-next-v0.8.39.md) | 未发布 | 候选未通过覆盖升级时的无障碍检查，相关改进并入 v0.8.40 |
| [v0.8.38](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.38) | 2026-12-30 | 改善设置、测量、订阅导入、DNS 与真实线路判定；减少大型节点目录、流量记录、策略审查和订阅解析的临时分配 |
| [v0.8.37](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.37) | 2026-12-29 | 网络测量首页和应用锁换成一笔图形，目标为空时参数面板直接弹出键盘 |
| [v0.8.36](docs/releases/weave-next-v0.8.36.md) | 待发布 | 网络测量和抓包改用一笔图形与底部操作条，实时连接、路由解释和设置页更新状态图形 |
| [v0.8.35](docs/releases/weave-next-v0.8.35.md) | 待发布 | 应用更新用一笔画显示进度，莫奈四主题加入整幅首页画作、页头和外观预览 |
| [v0.8.34](docs/releases/weave-next-v0.8.34.md) | 待发布 | 改善授权、订阅节点、通知及临时规则的边界处理；减少诊断导出、连接规则、节点索引及网络测量的重复处理 |
| [v0.8.33](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.33) | 2026-12-29 | 改善 DNS 证据、热点与订阅更新、可信网络及通知的边界处理；减少历史流量、规则、连接、订阅解析与地区列表的临时分配 |
| [v0.8.32](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.32) | 2026-12-29 | 改善二维码、证书认证、规则刷新和备份、LAN 导入的边界处理；减少诊断及列表处理的重复分配 |
| [v0.8.31](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.31) | 2026-12-29 | 改善订阅、导入、备份和共享连接的可靠性，减少大型节点目录、策略审查、网络诊断及配置生成的重复处理 |
| [v0.8.30](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.30) | 2026-12-29 | 订阅与备份可靠性、连接和列表展示修正，减少节点校验、匹配、连接历史解码和版本排序的重复工作 |
| [v0.8.29](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.29) | 2026-12-29 | 应用限额与流量计数、连接归属及关闭安全、自动连接和线路测速；减少诊断与网络状态的重复处理 |
| [v0.8.28](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.28) | 2026-12-28 | 诊断与连接证据校验、节点通知和自动恢复、流量记录授权切换；优化常用列表与本地记录处理 |
| [v0.8.27](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.27) | 2026-12-27 | 统一界面样式：浅色配色、卡片、区块标题和插画，订阅显示剩余流量，节点显示毫秒数，分流三列改为白卡 |
| [v0.8.26](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.26) | 2026-12-26 | 隐私检测交互圆环、节点延迟与成功率趋势、网络测量图表、应用限额与限制图标，修复阿拉伯语数字和单位顺序 |
| [v0.8.25](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.25) | 2026-12-26 | 实时连接流向图、网络记录时间线和规则命中条形图、线路延迟与抖动对比图、节点每日稳定性、统一延迟颜色 |
| [v0.8.24](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.24) | 2026-12-26 | 可信 Wi-Fi 暂停与手动连接优先、Tasker 控制、定时断开、桌面小组件与快捷方式、应用锁、鸿蒙代理步骤、按应用查看流量占比和管理连接、利用已有网络记录识别部分旧连接、按节点统计、CSV 和带本地时间的脱敏日志导出 |
| [v0.8.23](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.23) | 2026-12-26 | 自建服务分类、从连接生成规则、临时分流、新应用提醒、本地规则分享与批量导入、停用未命中规则、Wi-Fi 登录与中断时间线 |
| [v0.8.22](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.22) | 2026-12-25 | 固定出口备用节点，单节点详情和链接分享，显示名、隐藏与倍率筛选，批量下载测速和站点入口对比 |
| [v0.8.21](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.21) | 2026-12-25 | 订阅余量汇总和排序，按订阅设置更新与隐藏关键词，备份保留订阅偏好，换址保留匹配的引用和标签，更新回退、删除撤销和选中文字导入 |
| [v0.8.20](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.20) | 2026-12-25 | 兼容路由器的 fake-IP 解析，按订阅建议间隔更新，补齐错误翻译，修复工具页恢复和系统备份排除，首页区分节点故障与断网 |
| [v0.8.19](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.19) | 2026-12-25 | 诊断首页画成手机、节点、网站的一条路径，点一下即可检查；工具入口直接显示当前数值；未连接时可直接连接；使用指南改为图示 |
| [v0.8.18](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.18) | 2026-12-25 | 选节点改为连续列表；路由方案整页并排对比；安全与隐私画成数据流向图；订阅工具改为底部抽屉；备份、恢复中心、分流方案和 Tasker 页重做 |
| [v0.8.17](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.17) | 2026-12-25 | 节点连不上时首页曲线断开并显示“节点不通”；表单改为底部抽屉；按钮、圆角、字号、搜索框和加载动画统一 |
| [v0.8.16](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.16) | 2026-12-25 | 深色模式改为平面样式；订阅卡片缩小约三分之一；修复连接偶尔卡在“连接中” |
| [v0.8.15](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.15) | 2026-12-25 | 设置改为展开的图标条，DNS 和路由优先级改为图示；长说明精简，空页面、抽屉和整页统一；平板左右分栏 |
| [v0.8.14](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.14) | 2026-12-25 | 分流改为线束图，拖动图标即可换走法；订阅卡片用圆环表示用量和剩余天数，详情改为整页；路由解释画成路径 |
| [v0.8.13](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.13) | 2026-12-25 | 点一下首页的一笔画即可检测延迟；选择出口和应用改为整页，节点按地区分组并用线条表示延迟；横屏首页改为两栏 |
| [v0.8.12](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.12) | 2026-12-24 | Weave Share 改为一页：设备集中显示，添加设备时按对方的情况选择连接方式；临时授权默认 1 天、20 MiB/s |
| [v0.8.11](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.11) | 2026-12-24 | Weave Share 提供接收设备的设置网页，临时授权最长 7 天、最多 32 台；连接保护列出最近的断线 |
| [v0.8.10](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.10) | 2026-12-24 | 连接更快、启动更轻，首页静止时大幅降低处理器占用，安装包变小；修复小屏幕上弹窗、标题和设置卡片的显示问题 |
| [v0.8.9](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.9) | 2026-12-24 | 控件换成统一样式并加上动画与触感反馈；诊断页改为图示入口，网络与隐私检测整页显示并用分段圆环呈现结果；首页显示连接时长；合并重复入口，去掉大量说明文字；修复阿拉伯语大标题断词。 |
| [v0.8.8](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.8) | 2026-12-24 | 新增泄漏检测：实际发包检查流量、真实 IP、DNS、STUN 和用户证书有没有绕过代理；WebRTC 检测改为像网页一样询问 STUN 服务器；ChatGPT 和 Claude 显示所见地区；修复节点不支持 UDP 时 UDP 流量直连、暴露真实 IP 的问题。 |
| [v0.8.7](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.7) | 2026-12-24 | 断线恢复更快：节点失联几秒内重建连接，内核反复崩溃后不再等半小时；修复连接时更新 Weave 后可能一直没网的问题；被其他 VPN 接管时会提醒。 |
| [v0.8.6](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.6) | 2026-12-23 | 新增热点直连：其他设备连上手机热点就经过 Weave，不用装软件或填代理；可指定出口、限速和阻止设备。需要 Android 13+ 和 Shizuku 或 root 授权。 |
| [v0.8.5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.5) | 2026-12-23 | 新增服务分流、配置覆写、重复节点合并和 OpenVPN 文件导入：可为 AI、流媒体等六类服务分别指定出口，自己写的 YAML 在更新订阅后保留。 |
| [v0.8.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.4) | 2026-12-24 | 新增应用联网与限额、节点异常提醒、节点稳定性报告和按应用抓包：可按锁屏、后台或计费网络禁止单个应用联网，设置流量限额，并导出 PCAP。 |
| [v0.8.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.3) | 2026-12-23 | 网络记录、一键排查、网络测量和实时连接改为显示策略组和节点的名称，不再显示内部 ID。 |
| [v0.8.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.2) | 2026-12-23 | 新增网络测量：线路对比、上传和下载测速、UDP/QUIC/NAT 检测、TLS 证书检查、路由跟踪和 MTU。 |
| [v0.8.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.1) | 2026-12-23 | 新增网络记录、一键排查和诊断报告：可查已结束和失败的请求、DNS 查询与规则命中次数，逐段找出连不上的原因，并导出不含域名和地址的报告。 |
| [v0.8.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.8.0) | 2026-12-23 | 订阅里的坏节点不再影响其余节点导入和连接；支持更多订阅格式和分享链接；修复断开后马上重连、测速时离开应用的问题；内核升级到 mihomo v1.19.35。 |
| [v0.7.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.7.4) | 2026-12-22 | 精修卡片、线条与图标；保留规则、订阅和网络配置的编辑内容；改进连接守护状态和出口搜索。 |
| [v0.7.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.7.3) | 2026-12-20 | 设置页改为细线分组，快捷入口与主题预览更轻、更清晰，深色页面下的主题文字对比度修复。 |
| [v0.7.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.7.2) | 2026-12-19 | 页面进入后台时暂停装饰性背景动效，回到前台后恢复，减少无效动画工作。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-7-2-notes) |
| [v0.7.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.7.1) | 2026-12-19 | 恢复页面的玻璃层次与艺术留白，加入低对比度的流动背景弧线，统一页面切换、导航选中和按压反馈的节奏。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-7-1-notes) |
| [v0.7.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.7.0) | 2026-12-19 | 全面重做交互骨架：底部导航改为可滑动编辑轨，设置与分流改为线性视觉脊柱，统一线条插画与中性色层级，减少圆角容器和重复操作。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-7-0-notes) |
| [v0.6.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.6.0) | 2026-12-19 | 支持批量导入订阅、分流规则和 Hosts 清单，迁移应用出口，按地区、收藏或测速结果建组，定时断开并从实时连接添加规则。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-6-0-notes) |
| [v0.5.10](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.10) | 2026-12-19 | 可按余量筛选订阅、对比节点、按应用查看连接，搜索日志并对比不同日期的流量。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-10-notes) |
| [v0.5.9](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.9) | 2026-12-19 | 可从连接记录模拟分流，跨搜索批量选择应用。修复了重载失败后已删除的代理可能重新出现的问题。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-9-notes) |
| [v0.5.8](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.8) | 2026-12-19 | 刷新分流列表时保留滚动位置，切换筛选条件时回到首条结果。修复连接卡在「恢复中」的问题。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-8-notes) |
| [v0.5.7](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.7) | 2026-12-18 | 流量环随实际收发变化，分流图标更清晰，共享设备列表不完整时隐藏总数。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-7-notes) |
| [v0.5.6](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.6) | 2026-12-17 | 在 1 万个节点中退格改搜、复用 100 条匹配结果时，筛选耗时中位数缩短 99%。修复连接动画闪线。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-6-notes) |
| [v0.5.5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.5) | 2026-12-17 | 连接动画一笔成形，设置和搜索保留滚动位置，取消读取备份后停止导入。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-5-notes) |
| [v0.5.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.4) | 2026-12-16 | 在 1 万个节点中缩小搜索范围时，筛选耗时中位数缩短 65%。修复导入时部分协议参数丢失的问题。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-4-notes) |
| [v0.5.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.3) | 2026-12-15 | 连接守护显示后台限制和中断原因，支持重启解锁后重连，熄屏时暂停仪表盘采样。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-3-notes) |
| [v0.5.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.2) | 2026-12-15 | 后台换网后自动尝试恢复 VPN，系统允许时划掉最近任务也能保持连接。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-2-notes) |
| [v0.5.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.1) | 2026-12-15 | 减轻深色启动白闪，区分重名节点。8,192 条记录的出口标签生成耗时缩短约 86%。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-1-notes) |
| [v0.5.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.0) | 2026-12-15 | 按网络切换节点策略和 DNS，支持批量分流、Clash 路由导入、WebDAV 加密备份和 Android TV 遥控器。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#v0-5-0-notes) |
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
| [v0.5.17](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.17) | 2027-01-01 | 导航栏改为整列浅色底，选中底色随切换滑动，按钮有按压反馈；检测页改为一句结论加结果列表，补齐标题字体。首个在云端构建、签名和发布的版本。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-17-notes) |
| [v0.5.16](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.16) | 2027-01-01 | 更新清单换用新密钥和新地址，旧版可照常在应用内升级；连接等待较久时首页动画只重绘移动的光点。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-16-notes) |
| [v0.5.15](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.15) | 2027-01-01 | 修复策略组启动自动连接、切换后丢失手动出口、导入影响默认选择和网站规则范围问题。减少首页和策略组搜索时的重复排序与分配。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-15-notes) |
| [v0.5.14](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.14) | 2027-01-01 | 策略组校验失败后保留草稿，区分同名成员。修复网站规则跨订阅误选节点、分流标签和语言刷新，优化紧凑规则卡片。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-14-notes) |
| [v0.5.13](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.13) | 2027-01-01 | 新增跨订阅自定义策略组、程序/网站命名组分流、订阅引用保护、兼容加密备份，修复实际策略组入口及规则出口选择器。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-13-notes) |
| [v0.5.12](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.12) | 2027-01-01 | 增加签名官方清单备用联网验证，明确待确认状态，改善窄窗、接管菜单和连接事件交互。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-12-notes) |
| [v0.5.11](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.11) | 2027-01-01 | 修复普通账户连接初始化与故障诊断；新增四种网络接管模式、订阅默认出口成员、订阅更新回退、托盘重连和流量留存。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-11-notes) |
| [v0.5.10](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.10) | 2027-01-01 | 订阅导入、安全回退修正、主题和后台资源优化；替代 v0.5.9。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-10-notes) |
| [v0.5.8](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.8) | 2026-12-31 | 14 项功能完善与可靠性：导入、订阅、智能出口、分流、自动连接、加密备份、测速及界面交互。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-8-notes) |
| [v0.5.7](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.7) | 2026-12-31 | 安装器可正常关闭运行中的旧版再升级；与 Android/macOS 统一界面。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-7-notes) |
| [v0.5.6](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.6) | 2026-12-31 | 主题切换、可靠保存及更新安装等待与重试修复。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#win-v0-5-6-notes) |
| [v0.5.5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.5) | 2026-12-31 | 10 项功能完善：手动添加节点、离线规则预览、订阅与连接管理 |
| [v0.5.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.4) | 2026-12-31 | 10 项性能优化：减少流量图、节点列表与界面更新开销 |
| [v0.5.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.3) | 2026-12-30 | 10 轮修复：路由、连接状态、窗口生命周期与交互一致性 |
| [v0.5.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.2) | 2026-12-30 | 汇总近期主要 Windows 改进和真实网络、安装、升级验收 |
| [v0.5.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.1) | 2026-12-06 | Windows 首个稳定版 |
| [v0.5.0-rc2.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.0-rc2.1) | 2026-11-06 | 连接兼容与窗口响应 |
| [v0.5.0-rc2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.0-rc2) | 2026-11-05 | 安装位置与连接反馈 |
| [v0.5.0-rc1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.0-rc1) | 2026-11-05 | 新的 Windows 仪表盘 |

## macOS

Apple 芯片，macOS 14+。标签 `macos-vX.Y.Z`。

| 版本 | 日期 | 主要变化 |
|---|---|---|
| [v0.5.5](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.5.5) | 2027-01-02 | 隔离连接首页与主窗口弹窗的无关状态刷新；无排除节点时避免重复解析订阅，同时保留严格校验。原生回归验证首页忽略128次无关更新，未证明常驻内存下降。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-5-5-notes) |
| [v0.5.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.5.4) | 2027-01-02 | 减少主窗口与菜单栏重复刷新，修正并发核心退出计时；两次托管实测点击及 CPU 结果不一致，暖重开较快但常驻内存没有显著下降。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-5-4-notes) |
| [v0.5.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.5.3) | 2027-01-02 | macOS 15 及以上可选真正精简冷启动，安全不满足时保留普通可见路径；降低大型订阅暂存、节点排序与标签工作、独立回收隐藏页资源。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-5-3-notes) |
| [v0.5.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.5.2) | 2027-01-02 | 关闭窗口后离开 Dock、只留菜单栏图标，连接在后台继续；修复选择二维码图片后崩溃；释放的内存直接还给系统，3000 个节点时关窗后应用占用 82→33 MB；连接按钮外圈改为完整圆环。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-5-2-notes) |
| [v0.5.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.5.1) | 2027-01-02 | 订阅指纹直接读取已有内容，互传二维码按当前内容只生成一次。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-5-1-notes) |
| [v0.5.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.5.0) | 2027-01-01 | 全部页面、弹窗和迷你窗口重做，补齐按下、选择、切换和完成时的反馈；同机对比 0.4.4，逛完所有页面后内存 86→56 MB，关窗后 77→54 MB。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-5-0-notes) |
| [v0.4.4](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.4.4) | 2027-01-01 | 有界连接记录解析、后台主题图片解码、颜色与图标资源复用及常用控件反馈；保留原窗口、连接、签名与更新机制。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-4-4-notes) |
| [v0.4.3](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.4.3) | 2027-01-01 | 固定策略失效阻止对应流量；流量隐私期限、暂停、准确自然日记录与采样计数；静态官方更新检查保留原签名验证。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-4-3-notes) |
| [v0.4.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.4.2) | 2027-01-01 | 与安卓版一致的交织一笔画和细腻动效，主窗/菜单栏/迷你窗统一连接与检测状态、开关可用性和辅助功能。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-4-2-notes) |
| [v0.4.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.4.1) | 2027-01-01 | 连接中切换节点和规则不断线、按延迟、抖动和丢包选出口、固定端口、TUN 排除网段、内置拦截策略、降低分流页内存占用 |
| [v0.4.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.4.0) | 2027-01-01 | 首页中环闭合、菜单栏和迷你窗口、订阅与流量校验、连接及更新恢复。[分项说明](https://sundaysebasidian-byte.github.io/weave-client/quality-log.html#mac-v0-4-0-notes) |
| [v0.3.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.3.0) | 2026-12-31 | 修复订阅导入、四幅莫奈画作、降低 CPU 与内存占用 |
| [v0.2.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.2.0) | 2026-12-31 | 断网保护、策略包、组合规则、配置覆写、节点分享、系统权限引导 |
| [v0.1.1](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.1.1) | 2026-12-31 | 修复打开后立即闪退 |
| [v0.1.0](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/macos-v0.1.0) | 2026-12-31 | macOS 首个版本：TUN 模式、订阅与分流、与安卓版互通的备份、应用内更新 |

## iOS

源码在 [ios](ios/README.md) 目录中开发，尚未发布安装包。
