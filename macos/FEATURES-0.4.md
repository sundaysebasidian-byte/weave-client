# macOS 0.4 功能对照与取舍

对照项目已发布的 [Android 0.8.42](https://github.com/sundaysebasidian-byte/weave-client/tree/weave-next-v0.8.42/app/src/main/java/io/weave/client)、[Windows 0.5.8](https://github.com/sundaysebasidian-byte/weave-client/tree/windows-v0.5.8/windows)、[Mac 0.3.0](https://github.com/sundaysebasidian-byte/weave-client/tree/macos-v0.3.0/macos)。P0 优先保障用户能恢复联网和保留数据，P1 改善日常连接和诊断，P2 只在权限和系统能力匹配时考虑。各平台条目按功能比较，不表示共用实现。

| 用户任务 | Android / Windows 可借鉴行为 | Mac 0.3.0 的起点 | 0.4 选择与验收重点 |
|---|---|---|---|
| P0 安装与升级 | 安卓有下载与安装确认，Windows 有单独签名更新源和服务安装器 | 原签 ZIP、版本与 SHA-256 读回、手动更新服务 | 保持原证书。首次引导选择接管方式，钥匙串提示说明来源。暂存包跨启动重验，替换失败尝试退回，保留旧应用入口。0.3 升级由旧安装器执行 |
| P0 订阅安全 | 安卓逐项核对节点身份，Windows 自动应用前检查固定节点、来源和规模 | 预览、过滤、别名、自动刷新及上一版回退 | 下载后复核本地版本，保护固定节点、应用和规则出口、策略组及其依赖的中继。对同名换参提示手动审核。一次写入内容和元数据 |
| P0 失效出口 | 两端都能区分可用节点和异常出口 | 固定节点、自动策略、延迟测量 | 不把过滤为空的次要订阅还原为原始集合。重测超时项时保留成功读数。连接本身和出口是否可达分开显示 |
| P0 连接恢复 | Android 启动恢复有条件，Windows 可在核心退出后重试 | 会话归属检查、异常重连、TUN 断网保护、定时断开 | 手动停止、定时断开和退出取消待执行的重连。唤醒后检查同一会话，重测延迟。TUN 启动失败提供明确修复动作，不自动降级 |
| P0 系统代理和 TUN | 安卓 VpnService，Windows 代理和系统服务双路径 | 本机 HTTP、HTTPS、SOCKS，独立授权的 TUN 服务和 DNS 恢复 | 保留双方路径，首次选择系统代理不展示 TUN 安装按钮，系统禁用后台服务时引导到系统设置。进程和设置按归属清理 |
| P1 TCP、UDP 与 DNS | 安卓有 DNS 测试和网络设置，Windows 有独立 DNS 草稿 | DNS 策略、固定 Hosts、IPv6、UDP STUN、可按网络和端口分流 | 实时连接新增网络协议、端口及规则检索。用系统代理和独立 TUN 验证传输。单次 TCP 延迟不代替 UDP 或 DNS 泄漏测试 |
| P1 分流与规则 | 安卓路由解释与规则更新，Windows 按程序保存和搜索 | 规则、策略组、链式、域名、CIDR、进程、地理库、有效期和规则集 | 保留原能力。引用失效时拒绝错误路由。设置变化后明确提示重连，菜单栏可切换分流模式 |
| P1 连接诊断 | Windows 会冻结要关闭的连接范围 | 连接列表可搜索，但筛选后“全部关闭”仍关闭整个会话 | 冻结结果和会话，确认显示匹配数量。换会话、清空搜索或离开页面时停止后续处理。只关闭捕获的连接 ID |
| P1 流量与测速 | 安卓有本地流量归档，Windows 有流量日记和测速反馈 | 连接列表、流量归属、日统计、CSV 和手动探测 | 增量统计保留清空时的基线。可见时共用流量流，后台用同一次响应读取累计值和活跃连接，旧路径仍可回退。短连接没有命中快照时，应用归属和总量可能不同 |
| P1 驻留与电源 | 安卓快捷入口，Windows 可启动到托盘 | 菜单栏、启动连接、关闭主窗保持服务 | 选配启动收起主窗。菜单可查更新、测速、重连、定时。迷你浮窗跟随会话及应用锁，隐藏后停止要求实时读数。降低低电量模式下动效持续时间 |
| P1 可读性与动态 | 原项目的一笔画及四套莫奈主题 | 中部交叉与局部擦除会留下开口 | 中环共用切点和线宽。出口不通时只断开外侧尾线。低动态保留文字反馈。主窗、小窗与菜单保持同一组连接状态 |
| P2 平台特性 | 安卓 Tasker、热点和常开 VPN，Windows 服务安装和托盘 | 未采用付费 Apple 分发身份 | 不复制移动专属系统接口。不申请新签名权限。采用真实应用内迷你窗口，不宣称为系统 WidgetKit 小组件 |

## 可复核的设计来源

- [Surge 策略组](https://manual.nssurge.com/policy-groups/overview.html)及其[测速与重选](https://manual.nssurge.com/policy-groups/url-test.html)说明，帮助区分用户手选、自动策略与故障重测。保留用户已固定的选择。
- [Clash Verge Rev 快速设置](https://www.clashverge.dev/guide/quickstart.html)区分代理与 TUN。Mac 引导将接管方式放在安装服务之前。
- [Claude Duet 的 Mac 使用说明](https://support.claude.com/en/articles/18942477-install-and-use-claude-duet-for-mac)和[官方产品图](https://claude.com/product/claude-duet)启发了应用菜单内的更新检查与分层反馈。产品图是移动端示意，Mac 上保留 Weave 自己的系统控件、排版和配色。
- [Apple 关于共享容器的说明](https://developer.apple.com/documentation/xcode/accessing-app-group-containers)列出团队标识和签名约束。现有项目证书不能提供可核验的 Apple 团队共享容器，浮窗只访问主程序的内存状态。

## 核对代码入口

- Android 的 `subscription/SubscriptionUpdatePreview.kt`、`core/vpn/BootVpnReconnectReceiver.kt`、`core/diagnostics/TrafficArchive.kt`、`ui/DnsSettingsDialog.kt`、`ui/update/NextUpdateController.kt`。
- Windows 的 `windows/README.md`、`Weave.Windows.Core/ConnectionHealth.cs`、`FilteredConnectionClose.cs`、`ConnectionSampling.cs` 和 `TrafficDiary.cs`。
- macOS 的 `AppModel`、`SubscriptionVault`、`AppUpdater`、`MihomoController`、`CoreTelemetry`、`WeaveMacApp`、`WeaveStrands` 和原生测试。
