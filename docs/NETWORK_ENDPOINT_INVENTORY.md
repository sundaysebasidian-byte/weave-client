# 网络端点清单

这是公开预览版的可审计端点边界。Weave 不把这些请求汇总到自己的云服务；“用户主动”表示请求由用户导入、选择或点击触发，而不是后台遥测。

| 类别 | 端点/来源 | 触发条件 | 发送或返回的信息 |
| --- | --- | --- | --- |
| Android 本地内核观测 | 应用私有 cache 下 `core-observation/api.sock`（Unix socket，非 TCP） | 用户点击“读取实际命中”，或选择“链路终端”外观并停留在已连接的首页 | 父目录显式 0700；手动视图最多展示 40 条、两分钟清除；极客首页可见时每 3 秒读取并仅展示前 8 条，离开页面或退到后台即停。不保留响应中的源/目标地址、域名和规则匹配值，不向第三方发送快照 |
| Weave Share 设置网页（入站） | `http://{手机的本地网络地址}:7892/{密钥}/`，含 `proxy.pac` 和 `weave.mobileconfig` | 用户开启 Weave Share 且 VPN 已连接时监听，由接收设备打开 | 密钥由共享用户名和密码推出，凭据失效后返回 404。返回该凭据、端口和设置步骤；请求只读取路径、语言和系统类型，不保存。明文 HTTP，不经过外网 |
| 短时下载测速 | `https://speed.cloudflare.com/__down?bytes=1048576` | 用户点击首页或检测中心的测速按钮且 VPN 已连接 | 请求与 DNS 查询绑定到启动时的 Android VPN 网络。默认 1 次，可关闭或选 2、4 次，每次最多读取 1 MiB，拒绝重定向，正文不会落盘。界面分别显示 HTTPS 响应耗时与正文读取吞吐 |
| Android Weave Next 版本检查 | `https://api.github.com/repos/sundaysebasidian-byte/weave-client/releases?per_page=50&page={页码}` | 官方签名 ARM64 版打开应用时默认检查，每 24 小时最多一次；可在「关于 → 应用更新」关闭，仍可手动检查 | 匿名 HTTPS 请求；GitHub 可见请求出口 IP 及常规 HTTP 信息。无订阅、分流规则、设备标识或诊断上报；开关和检查时间仅保存在本机 |
| Android Weave Next 安装包下载 | 同仓库 `https://github.com/sundaysebasidian-byte/weave-client/releases/download/{已验证标签}/{对应 ARM64 APK 文件名}`，仅允许跳转到匹配该仓库附件路径的 `https://release-assets.githubusercontent.com` | 用户主动点击「下载并验证」 | 附件主机可见请求出口 IP 及常规 HTTP 信息；安装包在本机验证，只有用户通过系统选择器保存后才能在「文件」中发起安装；Weave 不自行安装 |
| Windows 版本检查与下载 | `https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/main/windows/releases/stable.txt`；经签名指向同仓库 `windows-v*` 发行附件及其允许的 GitHub CDN | 开关默认启用。窗口打开且未最小化或隐藏到托盘时，启动约 20 秒后自动检查，最长每 12 小时一次。可在设置关闭自动检查，仍可手动检查。安装须用户确认 | 匿名 HTTPS；GitHub 看到常规请求信息，不上传订阅、规则、设备标识或诊断数据。客户端验证更新清单签名及安装包长度和摘要；发布端另验证安装包签名，Windows 仍执行自己的确认与信任判断 |
| Android 自动化 | 应用私有的 automation 内容提供程序，本机 IPC | 用户对单个应用授予控制权限后 | 仅接受连接、断开、已有出口标识和订阅更新及其状态查询。返回结果码。网络请求使用原有节点和订阅地址 |
| 订阅 | 用户粘贴、扫描或选中文字后确认的 `https://` URL | 用户导入、手动更新或已授权应用请求更新启用的远程订阅。启用自动更新后按所选周期在后台更新（默认关闭） | 请求使用 HTTPS，自定义 User-Agent 仅发给同主机同端口。可单次经当前隧道重试。按订阅开启自动重试后先直连，可能暴露真实出口 IP，失败后通过当前隧道重试，节点方可见域名。默认关闭。响应在本机审计和加密保存 |
| 订阅节点集合 | 导入配置中明确列出的 HTTPS `proxy-providers` 地址 | 导入或更新该订阅时，一次最多 16 个集合；重复 URL 只取一次 | 同样执行 HTTPS、重定向、私网地址和大小检查；只展开节点，不下载 rule-providers。任何子集合失败都不覆盖旧订阅；启动 VPN 不重新下载这些文件 |
| 服务分类数据 | `https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/meta/geo/` 下固定名称的列表 | 用户在「服务分流」点按「更新」 | 匿名 HTTPS 请求；GitHub 可见出口 IP 及常规 HTTP 信息，不发送所选分类和出口。逐条校验后保存在本机，保留上一版 |
| 代理/目标 | 用户订阅中的服务器和用户访问的目标服务 | VPN 连接和应用流量 | 由第三方协议和目标服务决定；Weave 不承诺第三方不记录 |
| 加密 DNS | 用户选择的 DoH/DoT 端点（内置预设或自定义） | VPN 运行期间的 DNS 查询 | 加密 DNS 查询；自定义端点不会写入日志或诊断包。内置 DoH：`dns.alidns.com/dns-query`、`doh.pub/dns-query`、`cloudflare-dns.com/dns-query`、`dns.google/dns-query`、`dns.quad9.net/dns-query`、`dns.mullvad.net/dns-query`、`dns.adguard-dns.com/dns-query`、`family.adguard-dns.com/dns-query`；DoT 使用相同主机名（`doh.pub` 对应 `dot.pub`） |
| 引导 DNS | 默认 `223.5.5.5`、`119.29.29.29`；可选 `1.1.1.1`、`9.9.9.9` | 内核需要解析加密 DNS 服务器主机名时 | 明文 DNS 查询；不把它当作普通网站的加密解析器，也不宣称零泄漏 |
| macOS TUN 系统 DNS | `223.5.5.5` | macOS 版 TUN 连接期间，服务把各网络服务的系统 DNS 指向该地址，停止后还原 | 系统发出的 DNS 查询由隧道接管；服务异常退出而未还原时，查询以明文发往该地址 |
| macOS 出口延迟 | `https://www.gstatic.com/generate_204` | macOS 版连接成功时一次、连接中应用新设置后一次，以及用户点按首页的延迟或曲线 | 经当前出口的一次内核健康检查请求，只记录耗时 |
| macOS 节点测速 | `https://www.gstatic.com/generate_204` | macOS 版在节点列表点按「测速」 | 经每个节点各一次内核健康检查请求，只记录耗时 |
| macOS 自动节点健康探测 | `https://www.gstatic.com/generate_204` | macOS 版连接期间，自动节点组每 5 分钟（仅在使用时）。「最低延迟」还会对其中最快的 4 个节点各请求 5 到 10 次，用来比较抖动和丢包 | 内核健康检查请求 |
| macOS 网络与隐私检查 | `https://api4.ipify.org`、`https://api6.ipify.org`、`https://ipwho.is/`，以及 Google、YouTube、ChatGPT、Claude、X、TikTok、Netflix、Facebook、Disney+ 的公开页面；解析 `www.example.com` | 用户在 macOS 版「检测」页点按「运行检测」 | 出口 IP 与常规 HTTP 信息；不带 Cookie 或登录信息，结果只在内存中 |
| macOS 加密 DNS | 与安卓版相同的内置 DoH 列表或自定义 DoH/DoT；默认同时使用 `doh.pub`、`dns.alidns.com`、`1.1.1.1`；用户按域名指定的 DNS 可以是明文 IP；关闭 YouTube 限制模式时，YouTube 域名改用 `unfiltered.adguard-dns.com` | macOS 版连接期间的 DNS 查询 | 加密 DNS 查询；引导 DNS 为 `223.5.5.5`、`119.29.29.29` |
| macOS 版本检查与下载 | `https://api.github.com/repos/sundaysebasidian-byte/weave-client/releases?per_page=50`；同仓库 `macos-v*` 发行附件及 GitHub 的附件主机 | 默认开启：打开应用约 20 秒后、之后每天一次；可在设置关闭，仍可手动检查。发现新版后自动下载 | 匿名 HTTPS；GitHub 看到常规请求信息。下载后核对大小、SHA-256、版本和签名证书，重启应用时替换 |
| macOS 订阅与规则下载 | 用户填写的订阅、规则集、Clash 配置 HTTPS 地址 | 导入、手动更新，以及按所选周期自动更新订阅（默认每 24 小时，可关闭）；规则集在添加和手动更新时下载 | 与订阅导入相同的公网地址与重定向校验 |
| macOS 带宽与线路测试 | `https://speed.cloudflare.com/__down`、`/__up`、`https://www.gstatic.com/generate_204` | 用户在「检测」页点按开始 | 下载和上传合计最多约 400 MB；下载内容不保存，上传内容是临时数据 |
| Windows 测速 | `https://speed.cloudflare.com/__down`、`/__up` | 用户在「网络与隐私」页点按开始，且已连接 | 经当前出口，4 个并发连接，每个方向最长 8 秒，下载和上传合计最多 140 MB；下载内容不保存，上传内容是临时生成的数据 |
| Windows WebDAV 备份 | 用户填写的 HTTPS 文件夹 | 用户点按备份或恢复；开启自动备份后，内容有变化时至多每 6 小时一次 | 只上传用备份密码加密后的文件，不覆盖也不删除已有文件，拒绝重定向；服务器能看到用户名、文件大小和时间 |
| Windows 规则列表 | 用户填写的公网 HTTPS 地址 | 用户添加列表、更换链接或点按「更新列表」 | 直接下载，每份最多 16 MiB、40 万条；只保留能识别的域名、IP 网段和关键词；链接只加密存在本机和用户自己的加密备份里，不交给核心服务 |
| macOS NAT、证书和路由 | `stun.cloudflare.com:3478`、`stun.l.google.com:19302`；用户输入的域名或 IP | 用户在「检测」页点按对应按钮 | STUN 绑定请求；TLS 握手；`traceroute` 从本机发出 |
| macOS WebDAV 备份 | 用户填写的 WebDAV HTTPS 目录 | 手动备份或还原；开启自动备份后有改动时最多每 6 小时一次 | 只传输加密备份；账号和密码存在钥匙串 |
| [加密版本备份与桌面交换](WEBDAV_SNAPSHOTS.md) | 用户输入的 WebDAV HTTPS 目录 | 手动交换或单独开启约 6 小时一次的非计费网络同步 | PROPFIND、带条件的 PUT 或 GET。不跟随重定向，只传输加密备份，远程变更须预览确认。关闭同步后清除设备上的凭据及暂存副本 |
| 订阅用量 | 用户订阅的 HTTPS 地址 | 单独刷新或批量刷新已启用订阅 | HEAD 请求，仅解析用量头，不向其他服务发送订阅 |
| DNS 连续观察 | 当前内核的解析路径 | 用户点选后前台最多 12 次，每次间隔 10 秒 | 用当前配置查询输入的域名，离开即停止 |
| 候选节点对比 | ChatGPT 或 Claude 的既有 HTTPS 测试端点 | 用户选择服务并发起对比 | 每次至多 3 个候选出口。仅测试公开页面，不登录账号 |
| 场景检查 | `https://chatgpt.com/`、`https://claude.ai/` | 手动检查单个推荐节点 | 内核 HTTPS 检测，不携带登录信息。只显示响应时间或未成功 |
| 自动节点健康探测 | `http://www.gstatic.com/generate_204` 或用户指定的 HTTPS 地址 | VPN 运行期间按自动策略的间隔探测 | 仅发送内核健康检查请求，读取 HTTP 状态和 RTT；不经过 Weave 云端 |
| 可达性 | `https://www.gstatic.com/generate_204` | 用户主动执行内核可用性测试；在首页点一下曲线；IP 质量检测也会测量该端点 | HTTPS 请求和响应状态/RTT |
| 一键排查 | 用户输入的域名或 IP；走代理节点时另加 `https://www.gstatic.com/generate_204` | 用户点按「开始排查」；或在诊断页点按路径中的一段，此时目标固定为 `www.gstatic.com:443` | 按当前规则解析并连接目标：443 端口做 TLS 握手，80 端口发送一次 HTTP `HEAD`，其他端口只连接；结果只在内存中 |
| 网络测量：线路对比 | `https://www.gstatic.com/generate_204` 或用户输入的 HTTPS 网站 | 用户点按「开始测试」 | 直连和最多 5 个节点同时测量，每条线路 10 次新连接，各发送一次 `HEAD`；记录耗时和失败原因 |
| 网络测量：批量下载 | `https://speed.cloudflare.com/__down?bytes=25000000` | 用户选择节点和总量后点按开始，可能计费时再次确认 | 最多 5 个节点依次下载，按节点分配 10、50 或 200 MB 总下载预算，失败也不挪用份额。协议开销另计 |
| 网络测量：解锁入口对比 | `https://www.netflix.com/title/80057281`、`https://www.facebook.com/`、`https://www.disneyplus.com/` | VPN 已连接，用户选节点后点按开始 | 通过各节点的内核健康检查访问已有 HTTPS 入口，最多 3 个节点并行。仅展示测得的响应耗时，不推断地区或播放权限 |
| 网络测量：测速 | 下载 `https://speed.cloudflare.com/__down?bytes=25000000`，上传 `https://speed.cloudflare.com/__up`，或用户填写的地址 | 用户点按「开始测试」 | 先下载后上传，每个方向 4 个并发连接，最长 8 秒，流量上限 10、50 或 200 MB；下载内容不保存，上传内容为临时生成的数据 |
| 网络测量：UDP、QUIC 和 NAT | `stun.cloudflare.com:3478`、`stun.l.google.com:19302`，或只用用户填写的 STUN 服务器；QUIC 为 `www.cloudflare.com:443` | 用户点按「开始测试」 | STUN 绑定请求和一次 QUIC 握手；服务器可见并返回公网地址和端口。只有支持 RFC 5780 的服务器才能区分锥形 NAT 的过滤类型 |
| 网络测量：TLS 证书检查 | 用户输入的网站 | 用户点按「开始测试」 | 只做 TLS 握手，不发送 HTTP 请求 |
| 网络测量：路由跟踪和 MTU | 用户输入的网站，或所选节点的服务器 | 用户点按「开始测试」 | 不经代理，从本地网络直接发送 ICMP Echo；目标和沿途路由器可见真实 IP |
| IPv4 出口 | `https://api4.ipify.org` | 用户点击 IP 质量检测 | 当前请求视角的 IPv4 |
| IPv6 出口 | `https://api6.ipify.org` | 用户点击 IP 质量检测 | 当前请求视角的 IPv6（未取得时显示未知） |
| IP 元数据 | `https://ipwho.is` | 用户点击 IP 质量检测 | IP、地区、ASN、组织和第三方标签（取决于服务响应） |
| 边缘视角 | `https://www.cloudflare.com/cdn-cgi/trace`、`https://cp.cloudflare.com/generate_204` | 用户点击 IP 质量检测 | 边缘机房、HTTP 可达性和 RTT |
| 常用站点可达性与解锁入口证据 | `https://x.com/`、`https://www.tiktok.com/`、`https://www.youtube.com/`、`https://www.google.com/generate_204`、`https://chatgpt.com/cdn-cgi/trace`、`https://claude.ai/cdn-cgi/trace`、`https://www.netflix.com/title/80057281`、`https://www.facebook.com/`、`https://www.disneyplus.com/` | 用户在“网络与隐私检测”点击运行完整检测且 VPN 已连接 | 仅发送 HTTPS `GET` 的 `Range: bytes=0-0` 请求，记录 HTTP 状态和 RTT；不读取或保存网页正文。ChatGPT 和 Claude 改读 Cloudflare 的 `trace` 文本（最多 2 KB），只取其中的国家代码。Netflix/Facebook/Disney+ 仅作为入口响应证据，不能证明账号、内容或播放级解锁；401/403/429/重定向只表示服务或入口受限 |
| WebRTC 检测 | WebView 本地页面；`stun.cloudflare.com:3478` | 已连接时，用户主动运行网络与隐私检测或浏览器检测 | 页面像普通网页一样向 STUN 服务器询问自己的公网地址，服务器能看到该地址；WebView 不加载其他网络资源。候选地址和指纹只在本机内存展示 |
| 泄漏检测 | 隧道内：`https://api4.ipify.org`、`https://api6.ipify.org`、STUN `stun.cloudflare.com:3478`、`stun.l.google.com:19302`、`1.1.1.1:853`，以及 `o-o.myaddr.l.google.com` 的 TXT 查询；隧道外：上述 STUN 服务器中的一个 | 用户点按「运行完整检测」或「泄漏检测」 | 隧道外的一次 STUN 请求会让服务器看到真实公网地址，用来和代理出口对比；TXT 查询返回解析器的地址。明文 DNS 测试发往保留地址 `192.0.2.53`，不会离开手机。结果只在内存中 |
| 应用内第三方复核 | `https://www.dnsleaktest.com/`、`https://browserleaks.com/webrtc`、`https://browserleaks.com/javascript`、`https://browserleaks.com/ip` | 用户在隐私检测页明确点击对应测试 | 在受限 WebView 中显示；站点可看到当前出口 IP，并接收其测试所需的 DNS/浏览器请求。Weave 不抓取或保存页面结果；这些测试只代表该 WebView，不证明 Chrome 或其他应用无泄漏 |
| 热点直连 | 不新增固定端点；热点设备自己访问的目标 | 用户开启「热点直连」并打开热点（Android 13+，需 Shizuku 或 root 授权） | 热点设备的全部流量进入本机内核，按所选出口发出；直连出口不能访问手机自身的回环地址。授权通道是本机 Binder，不经网络 |
| 局域网互传 | 当前局域网中用户明确选择的私有 IPv4 | 用户点击生成或扫描一次性二维码/链接 | AES-256-GCM 密文；密钥只放在 `weave://` 链接 fragment，不放进 HTTP 请求 |

以下不是默认网络端点：Weave 没有账号、广告/统计、崩溃上报、远程配置、静默安装、内置节点或集中式控制 API。固定端点、协议和用户可配置端点发生变化时，必须同步修改本清单、[`PRIVACY.md`](../PRIVACY.md) 和发布审计。
