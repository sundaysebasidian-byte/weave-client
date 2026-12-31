# Weave for macOS

原生 SwiftUI 客户端，当前支持 macOS 14+、Apple Silicon arm64。仍处于产品加固阶段；验收状态见 [产品验收账本](../docs/PRODUCT_READINESS.md)。

## 安装

从 [发布页](https://github.com/sundaysebasidian-byte/weave-client/releases) 下载 `Weave-macOS-X.Y.Z-arm64.zip`，解压后把 `Weave.app` 拖进“应用程序”。应用没有经过 Apple 公证，首次打开会被系统拦下：在“系统设置 → 隐私与安全性”里点“仍要打开”（macOS 14 也可以按住 Control 点图标选“打开”）。要用 TUN，安装一次 TUN 服务（首次打开的引导或设置页的“系统权限”）。

首次打开和每次更新后，macOS 可能询问钥匙串密码（应用只有自签名证书，系统按每个构建单独放行）：输入开机密码并点“始终允许”。

之后应用会自己检查更新：下载后核对大小、SHA-256、版本号和签名证书，重启生效；更新后在设置页点一次“更新 TUN 服务”。

## 当前能力

- Keychain + AES-256-GCM 订阅库；密钥不可用或库损坏时进入只读状态，保留原文件。
- 导入 Clash / Mihomo、sing-box、Xray / V2Ray、SIP008、WireGuard、OpenVPN 配置和分享链接，支持链接、文件和二维码。无法使用的节点单独列出，不影响其他节点。订阅按周期自动更新，显示用量与到期，可按关键词和倍率过滤、改名、隐藏，可回退到更新前。
- 只把选中的订阅和分流规则指向的订阅节点交给核心；移除订阅中的监听器、控制器、脚本和远程规则配置。会话使用随机回环端口和认证密钥，目录 0700、配置 0600，带进程租约的清理保留未知文件。
- 本地代理模式接管 HTTP/HTTPS/SOCKS 系统代理。恢复时逐项检查归属，保留用户后来做的修改；失败时保留可重试日志。
- 首页沿用安卓版的内容与样式：导航在左侧，一笔曲线、下载/上传/延迟读数、底部胶囊（出口、TUN 或系统代理、开关），浅色与深色。CI 把主要页面截成图片（`Weave-macOS-home-screens`）。
- 分流：规则 / 全局 / 直连；按应用指定出口；海外服务分类（与安卓版同一份列表）；域名、IP、端口、协议、进程、GeoSite、GeoIP 规则，可设有效期；策略组和链式代理；远程规则集和 Clash 规则导入；固定 Hosts 与按域名指定 DNS；分流测试；国内直连。指向已删除订阅或节点的规则会阻止流量，不会改走别处。
- 备份读写安卓版的加密备份格式，可存到 WebDAV 并自动备份；Weave LAN Transfer v1 局域网互传。
- 检测：网络与隐私检查、带宽测速、线路质量、NAT、TLS 证书、路由追踪、实时连接、节点测速、按天的流量统计与 CSV 导出。
- 断网保护（默认关闭，仅 TUN）；离线策略包（`weave-policy/v1`，安装后默认停用）；“或 / 非”组合规则；配置覆写（YAML 补充节点、策略组、规则和 DNS）；单节点分享链接和二维码。
- DNS、IPv6、UDP STUN、自动节点策略；九种外观、十一种语言、菜单栏、开机启动、打开后自动连接、意外断开重连、定时断开、应用锁。

## 与安卓版的差别

macOS 上做不到，因此没有做：系统级“始终开启”（需要 Network Extension 授权）；按应用限速、流量配额、抓包和 Weave Share 热点共享（依赖安卓版修改过的内核与系统接口）；受信任 Wi-Fi 自动暂停（需要定位权限）；Tasker、小组件、快捷设置开关（安卓专有，用菜单栏代替）。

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

HTTPS 导入使用系统 libcurl，在创建 socket 前校验随后实际连接的地址；拒绝本机、内网和保留地址，每次重定向均重新校验。证书与主机名校验保持开启，响应解压后限 5 MiB，响应头限 64 KiB。已连接时，通过本会话核心的认证 DNS API 获取真实公网地址并固定到该次 HTTPS 请求，避免把 TUN 的 fake-IP 当作公网目的地。隔离的真实 TLS/DNS 测试覆盖这些边界；它们不替代外网防泄漏验收。休眠、切换 Wi-Fi、IPv6 上游和实体 Mac 上的首次打开流程尚未验收。

## 内核与供应链

`Resources/mihomo` 固定到 `core-lock.properties` 指定的源码和工具链，当前仅打包 darwin/arm64。Swift 依赖由 `Package.resolved` 固定到提交，Yams 与其 LibYAML 许可证位于 `Resources/Licenses/`。核心来源及重建说明见 [CORE_PROVENANCE](../docs/CORE_PROVENANCE.md)。
