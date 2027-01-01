# Weave for macOS

原生 SwiftUI 客户端，当前支持 macOS 14+、Apple Silicon arm64。仍处于产品加固阶段；验收状态见 [产品验收账本](../docs/PRODUCT_READINESS.md)。

## 安装

1. 在[官网](https://sundaysebasidian-byte.github.io/weave-client/#get-macos)或 [macOS 正式发布列表](https://github.com/sundaysebasidian-byte/weave-client/releases?q=macos-v&expanded=true)下载 Apple Silicon 版 ZIP。核对发布页的 SHA-256，解压后将 `Weave.app` 拖到“应用程序”，再从那里打开。
2. Weave 使用项目原有自签名证书，未经 Apple 公证。首次打开若被拦截，请先确认下载来源和校验结果。信任此副本时，可按 [Apple 的说明](https://support.apple.com/zh-cn/102445)在“系统设置 → 隐私与安全性”中为这一个应用选择“仍要打开”。不要关闭系统安全保护。
3. 系统代理适用于遵循系统设置的程序，无需安装 TUN 服务。需要全设备 TUN 时，在引导或“设置 → 系统权限”里安装服务，由你确认管理员授权。局域网互传和本地 WebDAV 才需要局域网权限。
4. 钥匙串用于解锁本机订阅库。首次打开或升级后若 macOS 再次询问，先确认请求来自你安装的 Weave，再决定是否允许。不要把登录密码填到订阅页面。

## 使用与恢复

- 从应用菜单或设置检查更新。下载后会核对大小、SHA-256、版本与原证书。点击“重启并安装”后，使用 TUN 的用户仍需按提示更新服务，系统代理可独立使用。
- 由 0.4.0 或更高版本发起的更新能重新校验已暂存的安装包，并在替换验证或启动重启助手失败时尝试恢复。升级后可从设置查看缓存中的上一版副本。缓存可能被系统清理，遇到启动问题也可从正式发布列表重新下载原版。先退出 Weave，再将核对过的应用拖回原位置。不要清理钥匙串和订阅数据。
- 启用菜单栏图标后，关闭主窗会保留连接。可选择启动后收起主窗，或用 ⇧⌘M 打开迷你窗口。小窗随应用退出，不需要 WidgetKit 或额外共享容器。应用上锁时隐藏读数、节点和连接操作。
- 实时连接可按主机、应用、节点、规则、协议或端口搜索。批量关闭只作用于确认时选中的会话和标识，筛选状态下不会关闭其他连接。

## 当前能力

- Keychain + AES-256-GCM 订阅库；密钥不可用或库损坏时进入只读状态，保留原文件。
- 导入 Clash / Mihomo、sing-box、Xray / V2Ray、SIP008、WireGuard、OpenVPN 配置和分享链接，支持链接、文件和二维码。无法使用的节点单独列出，不影响其他节点。订阅按周期自动更新，显示用量与到期，可按关键词和倍率过滤、改名、隐藏，可回退到更新前。
- 只把选中的订阅和分流规则指向的订阅节点交给核心；移除订阅中的监听器、控制器、脚本和远程规则配置。会话使用随机回环端口（可在设置里固定代理端口）和认证密钥，目录 0700、配置 0600，带进程租约的清理保留未知文件。
- 本地代理模式接管 HTTP/HTTPS/SOCKS 系统代理。恢复时逐项检查归属，保留用户后来做的修改；失败时保留可重试日志。
- 首页采用 Android 同一原始一笔画参数与交织路径；连接建立、出口待验证、检测中和检测失败使用相同主窗、菜单栏与迷你窗状态；系统减弱动态效果、窗口不可见和节能时停止持续绘制。导航在左侧，曲线可通过键盘与辅助功能重新检测延迟，下载/上传、延迟及底部胶囊保留。CI 把主要页面截成图片（`Weave-macOS-home-screens`）。
- 连接中切换节点、改规则或 DNS 会直接交给正在运行的核心，隧道、系统代理和已建立的连接保持不变；核心拒绝新配置时继续用原来的。只有固定端口、TUN 排除网段和断网保护需要重新连接。
- 自动选择会对延迟最低的几个节点多次测量，综合延迟、抖动和丢包选出口；差别不明显时不切换。
- 分流：规则 / 全局 / 直连；按应用指定出口；海外服务分类（与安卓版同一份列表）；域名、IP、端口、协议、进程、GeoSite、GeoIP 规则，可设有效期；策略组和链式代理；远程规则集和 Clash 规则导入；固定 Hosts 与按域名指定 DNS；分流测试；内置策略（国内直连，以及默认关闭的屏蔽成人网站、屏蔽广告和跟踪）。指向已删除订阅或节点的规则会阻止流量，不会改走别处。
- 备份读写安卓版的加密备份格式，可存到 WebDAV 并自动备份；Weave LAN Transfer v1 局域网互传。
- 检测：网络与隐私检查、带宽测速、线路质量、NAT、TLS 证书、路由追踪、实时连接、节点测速、按天的流量统计与 CSV 导出。
- 断网保护（默认关闭，仅 TUN）；离线策略包（`weave-policy/v1`，安装后默认停用）；“或 / 非”组合规则；配置覆写（YAML 补充节点、策略组、规则和 DNS）；单节点分享链接和二维码。
- DNS（按域名指定时也可填内网 DNS 的 IP）、HTTP/3 DNS、IPv6、UDP STUN、阻止经过代理的 QUIC、TUN 排除网段、自动节点策略；九种外观、十一种语言、菜单栏、开机启动、打开后自动连接、意外断开重连、定时断开、应用锁。

## 与安卓版的差别

macOS 上做不到，因此没有做：系统级“始终开启”（需要 Network Extension 授权）；按应用限速、流量配额、抓包和 Weave Share 热点共享（依赖安卓版修改过的内核与系统接口）；受信任 Wi-Fi 自动暂停（需要定位权限）；Tasker 和快捷设置开关。当前签名没有可用于共享容器的 Apple 开发团队身份，因此提供应用内浮窗和菜单栏，不安装 WidgetKit 扩展。

流量统计按正在进行的连接估算。Mac 的备份在手机上还原时会清空手机里的应用分流，按关键词的策略组变成固定成员。

## 构建与验证

在 Apple Silicon Mac 上使用 Swift 6 / Xcode 16+：

```bash
# Test fixtures need python3 on PATH with OpenSSL >= 1.1.1 (CI uses Python 3.13).
bash macos/test.sh --jobs 4
bash macos/build-app.sh
```

打包脚本核对 `core-lock.properties` 的内核 SHA-256，缺失或不匹配即失败。输出位于新的 `macos/build/package.XXXXXX/` 目录，包含 `Weave.app`、ZIP、ZIP SHA-256 和 `manifest.json`。不会覆盖已有包。App 内含源码 commit、dirty 标记及第三方许可证。

默认使用 ad-hoc 签名，只是本地测试预览（不能用 TUN）。正式版由 `macOS release` 工作流用固定的自签名证书签名（见 [发布流程](../docs/RELEASING.md)），没有 Developer ID 签名及 Apple 公证。Apple 公证发行模式须从干净提交构建，显式设置 `WEAVE_MAC_RELEASE=1`、`WEAVE_MAC_SIGN_IDENTITY` 和已有 Keychain 公证配置 `WEAVE_MAC_NOTARY_PROFILE`；公证成功并装订票据后才生成最终 ZIP。脚本不会创建证书、账号或公证凭据。

## TUN 与连接状态的范围

TUN 由 root 核心服务运行内置 Mihomo。没有 Apple 开发者账号，所以不用 SMAppService：应用在设置页用管理员密码把自己复制到 `/Library/PrivilegedHelperTools/io.weave.client.macos.host/` 并写入一个 LaunchDaemon，之后连接不再要密码。服务只接受与自己用同一证书签名的应用；ad-hoc 构建不能用 TUN。应用更新后需要在设置页点一次“更新 TUN 服务”。卸载按钮会删除服务和它的全部文件。

TUN 开启时，各网络服务的系统 DNS 临时改为 223.5.5.5（局域网 DNS 的查询不经过隧道，核心拦不到），停止、应用退出或核心崩溃时改回原值；期间被你改过的项保持你的值。服务进程本身被强制杀掉时，DNS 停在 223.5.5.5（仍可解析），下次连接或重启时还原。默认请求 TUN，启动失败时不会自动降级。本地代理模式由用户关闭 TUN 开关后使用，仅覆盖遵循系统代理的应用。

带 TUN 的构建需要一张代码签名证书（可以是自己生成的）：`WEAVE_MAC_SIGN_IDENTITY=<证书 SHA-1> bash macos/build-app.sh`。CI 的 `Weave-macOS-arm64-tun-trial` 产物就是这样打的试用包（`build-trial.sh`），证书用完即弃，所以换装新版本后要点一次“更新 TUN 服务”。`test-tun-acceptance.sh` 在一次性 GitHub macOS 运行器上用临时证书实际安装服务、跑 TUN、杀进程、卸载。

### 断网保护

由 root 服务在系统防火墙 pf 里加载一组只属于 Weave 的规则（锚点 `com.apple/000.io.weave.client`），不清除也不改写你自己的规则；系统防火墙被别的软件改到没有 `com.apple/*` 锚点且另有规则时，会提示无法开启。开启后，除隧道、本机、局域网、DHCP 和 root 进程（核心自身）之外的出站流量被拒绝。核心崩溃、服务被杀或连接意外中断时保护继续生效；手动断开、关闭开关、卸载或更新服务、重启 Mac 时解除。界面无法解除时，可在终端运行 `sudo pfctl -a com.apple/000.io.weave.client -F rules`，或重启。

限制：开机到 Weave 连接之前没有保护；root 身份运行的系统服务不受限制；pf 不是 Apple 的公开应用接口，macOS 大版本更新后需要复测。

连接检查确认属于本会话的核心进程、认证控制 API、监听端口；TUN 模式还核对 IPv4/IPv6 路由。它们不等同于外网节点可达或 DNS 无泄漏。没有开启断网保护时，未连接或核心退出后其他应用仍使用原网络。“网络与隐私检测”只在点按时运行，结果只说明当时的情况。休眠与网络切换验收仍在开发中。

HTTPS 导入使用系统 libcurl，在创建 socket 前校验随后实际连接的地址；拒绝本机、内网和保留地址，每次重定向均重新校验。只有明确通过地址检查的目标在 TCP 建连失败时可借用系统代理重试，重试沿用本次核准的数字地址。地址被拒、DNS 无法核准、证书或主机名校验失败时直接停止。第三方隧道若只提供保留地址且无法核实真实目标，需要先在其设置中为订阅域名启用真实地址解析。证书与主机名校验保持开启，响应解压后限 5 MiB，响应头限 64 KiB。已连接时，通过本会话核心的认证 DNS API 获取真实公网地址并固定到该次 HTTPS 请求，避免把 TUN 的 fake-IP 当作公网目的地。隔离的真实 TLS/DNS 测试覆盖这些边界；它们不替代外网防泄漏验收。休眠、切换 Wi-Fi、IPv6 上游和实体 Mac 上的首次打开流程尚未验收。

## 内核与供应链

`Resources/mihomo` 固定到 `core-lock.properties` 指定的源码和工具链，当前仅打包 darwin/arm64。Swift 依赖由 `Package.resolved` 固定到提交，Yams 与其 LibYAML 许可证位于 `Resources/Licenses/`。核心来源及重建说明见 [CORE_PROVENANCE](../docs/CORE_PROVENANCE.md)。
