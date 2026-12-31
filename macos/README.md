# Weave for macOS

原生 SwiftUI 客户端，当前支持 macOS 14+、Apple Silicon arm64。仍处于产品加固阶段；验收状态见 [产品验收账本](../docs/PRODUCT_READINESS.md)。

## 当前能力

- Keychain + AES-256-GCM 订阅库；密钥不可用或库损坏时进入只读状态，保留原文件。
- HTTPS、本地文件、二维码、URI/Base64 与 Clash YAML/JSON 使用一致的导入流程。Yams 6.2.2 固定版本负责结构化解析；先限制文档数量、嵌套深度、节点数量和锚点展开规模。重复键、重名节点和暂不支持的 URI 参数明确报错。
- 持久化订阅/固定节点选择；节点消失时要求重新选择；刷新先预览增删变化，保存后下次连接生效。
- 只把选中的订阅和分流规则指向的订阅节点交给核心；移除订阅中的监听器、控制器、脚本和远程规则配置。会话使用随机回环端口和认证密钥，目录 0700、配置 0600，带进程租约的清理保留未知文件。
- 本地代理模式接管 HTTP/HTTPS/SOCKS 系统代理。恢复时逐项检查归属，保留用户后来做的修改；失败时保留可重试日志。
- 首页沿用安卓版的内容与样式：导航移到左侧，一笔曲线、下载/上传/延迟读数、底部胶囊（出口、TUN 或系统代理、开关），浅色与深色。CI 把主要状态截成图片（`Weave-macOS-home-screens`）。
- Weave LAN Transfer v1 一次性加密互传，发送端确认短码和 AES-GCM 校验。
- 分流：规则 / 全局 / 直连；按应用指定出口；海外服务分类（与安卓版同一份列表）；本地域名与 IP 规则；国内直连；一次连接可同时使用多个订阅的节点。指向已删除订阅或节点的规则会阻止流量，不会改走别处。
- 检测：网络与隐私检查（出口地址、DNS、常用服务）、实时连接（可关闭单条或全部）、节点测速（仅对本次连接载入的订阅）。
- DNS、IPv6、UDP STUN、自动节点策略；九种外观、十一种语言、菜单栏、开机启动、打开后自动连接、应用锁。少见的错误提示在部分语言下显示英文。

## 与安卓版的差别

macOS 上做不到或没有意义、因此没有做：始终开启与断网保护（需要 Network Extension 授权）；按应用限速、流量配额、抓包和 Weave Share 热点共享（依赖安卓版修改过的内核与系统接口）；受信任 Wi-Fi 自动暂停（需要定位权限）；Tasker、小组件、快捷设置开关（安卓专有，用菜单栏代替）。

尚未移植：备份与 WebDAV、测速与线路 / NAT / TLS / 路由追踪工具、流量日历与报告、自定义策略组、链式代理、远程规则集、导入 Clash 规则和配置覆盖、OpenVPN 与 sing-box / Xray / SIP008 / WireGuard 配置导入、订阅自动更新与节点过滤词。

## 构建与验证

在 Apple Silicon Mac 上使用 Swift 6 / Xcode 16+：

```bash
# Test fixtures need python3 on PATH with OpenSSL >= 1.1.1 (CI uses Python 3.13).
bash macos/test.sh --jobs 4
bash macos/build-app.sh
```

打包脚本核对 `core-lock.properties` 的内核 SHA-256，缺失或不匹配即失败。输出位于新的 `macos/build/package.XXXXXX/` 目录，包含 `Weave.app`、ZIP、ZIP SHA-256 和 `manifest.json`。不会覆盖已有包。App 内含源码 commit、dirty 标记及第三方许可证。

默认使用 ad-hoc 签名，只是本地测试预览（不能用 TUN），尚未经过 Developer ID 签名及 Apple 公证。Apple 公证发行模式须从干净提交构建，显式设置 `WEAVE_MAC_RELEASE=1`、`WEAVE_MAC_SIGN_IDENTITY` 和已有 Keychain 公证配置 `WEAVE_MAC_NOTARY_PROFILE`；公证成功并装订票据后才生成最终 ZIP。脚本不会创建证书、账号或公证凭据。

## TUN 与连接状态的范围

TUN 由 root 核心服务运行内置 Mihomo。没有 Apple 开发者账号，所以不用 SMAppService：应用在设置页用管理员密码把自己复制到 `/Library/PrivilegedHelperTools/io.weave.client.macos.host/` 并写入一个 LaunchDaemon，之后连接不再要密码。服务只接受与自己用同一证书签名的应用；ad-hoc 构建不能用 TUN。应用更新后需要在设置页点一次“更新 TUN 服务”。卸载按钮会删除服务和它的全部文件。

TUN 开启时，各网络服务的系统 DNS 临时改为 223.5.5.5（局域网 DNS 的查询不经过隧道，核心拦不到），停止、应用退出或核心崩溃时改回原值；期间被你改过的项保持你的值。服务进程本身被强制杀掉时，DNS 停在 223.5.5.5（仍可解析），下次连接或重启时还原。默认请求 TUN，启动失败时不会自动降级。本地代理模式由用户关闭 TUN 开关后使用，仅覆盖遵循系统代理的应用。

带 TUN 的构建需要一张代码签名证书（可以是自己生成的）：`WEAVE_MAC_SIGN_IDENTITY=<证书 SHA-1> bash macos/build-app.sh`。CI 的 `Weave-macOS-arm64-tun-trial` 产物就是这样打的试用包（`build-trial.sh`），证书用完即弃，所以换装新版本后要点一次“更新 TUN 服务”。`test-tun-acceptance.sh` 在一次性 GitHub macOS 运行器上用临时证书实际安装服务、跑 TUN、杀进程、卸载。

连接检查确认属于本会话的核心进程、认证控制 API、监听端口；TUN 模式还核对 IPv4/IPv6 路由。它们不等同于外网节点可达、DNS 无泄漏或断线锁网。未连接或核心退出时，其他应用仍可能使用原网络。“网络与隐私检测”只在点按时运行，结果只说明当时的情况。休眠与网络切换验收仍在开发中。

HTTPS 导入使用系统 libcurl，在创建 socket 前校验随后实际连接的地址；拒绝本机、内网和保留地址，每次重定向均重新校验。证书与主机名校验保持开启，响应解压后限 5 MiB，响应头限 64 KiB。已连接时，通过本会话核心的认证 DNS API 获取真实公网地址并固定到该次 HTTPS 请求，避免把 TUN 的 fake-IP 当作公网目的地。隔离的真实 TLS/DNS 测试覆盖这些边界；它们不替代外网防泄漏验收。休眠、切换 Wi-Fi、IPv6 上游和实体 Mac 上的首次打开流程尚未验收。

## 内核与供应链

`Resources/mihomo` 固定到 `core-lock.properties` 指定的源码和工具链，当前仅打包 darwin/arm64。Swift 依赖由 `Package.resolved` 固定到提交，Yams 与其 LibYAML 许可证位于 `Resources/Licenses/`。核心来源及重建说明见 [CORE_PROVENANCE](../docs/CORE_PROVENANCE.md)。
