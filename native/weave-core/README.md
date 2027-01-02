# Weave Core · Rust 研究原型

本目录独立于三端产品。仅用于一次性实验环境中的 TCP 和 UDP 研究，使用合成配置。研究分支的源码和测试日志公开，禁止提交订阅、真实节点、账号密码、密钥或用户流量。现有应用、默认内核、服务、签名、更新清单和发布工作流均保持原样。

## 能力与边界

- 不依赖第三方 crate。核心仅在系统接口模块使用 unsafe。[ready.rs](src/ready.rs) 调用 Unix poll 和 Windows WSAPoll 等待套接字事件，[darwin.rs](src/darwin.rs) 单独调整 macOS 套接字的发送缓冲区以容纳大数据报。独立命令行和研究动态库均只在 IPv4 回环地址监听。入站无认证，同机的其他进程也可能访问此端口。
- 同一端口识别 SOCKS5 CONNECT 和 HTTP/1.0、HTTP/1.1 CONNECT。支持 IPv4、IPv6 和 ASCII 域名。可直连、拒绝、转给 SOCKS5 或 HTTP CONNECT 上游。SOCKS5 出站支持用户名和密码，协议本身不加密。
- 策略保留第一条匹配的语义。域名按完整标签查表，IP 按已配置的前缀长度查表，关键词和端口范围顺序匹配。代理出口把域名交给上游。只有明确选择 DIRECT 的域名才会走本地解析。默认使用系统解析，配置 DNS 声明后改用研究解析器。代理失败不切换直连。
- 自动检测同一 TCP 段中握手之后的数据，支持双向半关闭。配置先完整编译，成功后才替换。以请求握手解析完成时读取的策略为准，已经转发的连接不受新规则影响。停止会中断现有连接。
- 命令行默认和实验动态库均限制 128 条并发连接。Rust 与命令行接口可显式调整，Windows 和 macOS 上限 512，其他系统上限 256。握手、系统解析和上游连接使用独立线程，Windows 和 macOS 会保留至多 4 个空闲握手线程，避免短连接反复创建线程。超额连接直接关闭。握手读取和单次阻塞写入有 6 秒超时，系统 DNS 解析时长由操作系统决定。停止等待会话排空有 8 秒上限。
- [TCP 转发](src/relay.rs)按连接序号轮流接管。Windows 和 macOS 容量不超过 128 时默认用 2 个线程，容量更大时默认用 4 个。其他系统默认用 4 个，所有系统最多使用与容量相同的线程数。线程在套接字可读、可写、有新连接或写入超时后唤醒，空闲时不轮询。Unix 使用本地套接字对通知，macOS 通过 [kqueue](src/kqueue.rs) 注册读写事件，Windows 使用 [I/O 完成端口](src/iocp.rs) 分批接收套接字通知，底层调用封装在 [port.rs](src/port.rs)。每个转发线程接收首条连接后分配 128 KiB 共用缓冲区，Unix 每轮每个方向最多读取一次。Windows 读满后每个方向一次处理至多 4 块，再交还事件队列。
- 对端接收过慢时，仅保存该方向未写完的一块并暂停继续读取。另一个方向仍能独立传输，连续 6 秒写入无进展则断开。stats 中 tcp_backpressure 记录需要暂存的次数。若每条隧道都双向阻塞，128 条隧道的暂存数据上限为 32 MiB，另有共享缓冲区、操作系统套接字及其他进程开销。
- 产品仍使用 Mihomo。完整 Clash YAML、控制器、自动选路、加密代理协议、进程规则和产品 VPN 生命周期仍有缺口。未验证真机耗电、蜂窝切换、长待机或真实订阅。

### TUN 数据面

[Tun](src/tun/mod.rs) 接收原始 IPv4 和 IPv6 包。宿主串行调用 input 和 poll，管理设备、地址、路由和套接字保护。容量为 1 到 512，MTU 范围为 1280 到 9000。TCP 支持半关闭、乱序、重传、零窗口探测和协商后的选择确认。仅累计确认能释放待重传数据。UDP 支持分片重组和分片回包。

- 仅在隔离测试机上使用 [桌面适配器](validation/tunnel.py) 和 [Android VpnService 测试应用](validation/vpn)。实验性 Wintun 双环和 macOS 私有多消息调用未通过产品验收。Windows 工作集对队列大小敏感。
- UDP、TCP 端口 53 进入内核 DNS。虚拟地址映射最多 4096 项，租约 300 秒，回答 TTL 为 60 秒。满池时新名称返回 SERVFAIL。支持 DNS-REAL、DNS-HOST、DNS-POLICY 和 DNS-MODE。
- 使用 cargo build --release --locked --offline --example weave_lab 构建。在支持非特权网络命名空间和 /dev/net/tun 的 Linux 环境执行 unshare --user --map-root-user --net python3 validation/window.py --loss，可核对双栈双向丢包后的字节内容。

### Windows 转发

每个转发线程使用独立的 [I/O 完成端口](https://learn.microsoft.com/en-us/windows/win32/api/ioapiset/nf-ioapiset-createiocompletionport)，每批最多取 64 个完成事件。每个方向挂起一次零长度 [WSARecv](https://learn.microsoft.com/en-us/windows/win32/api/winsock2/nf-winsock2-wsarecv) 等待通知，随后用共用缓冲区实际读取数据并判断流结束。写不完的部分交给异步 WSASend。每个请求单独持有 OVERLAPPED 和待发送数据，即使连接关闭也等到收到对应的完成通知才回收。停止时排空在途请求。使用 [FILE_SKIP_SET_EVENT_ON_HANDLE](https://learn.microsoft.com/en-us/windows/win32/api/winbase/nf-winbase-setfilecompletionnotificationmodes) 关闭文件对象的冗余事件通知，同步完成的请求仍会进入完成端口。每端套接字将 SO_SNDBUF 和 SO_RCVBUF 设为 256 KiB。工作集没有覆盖这些系统缓冲区，不能把进程内存视为总内存。512 条连接若同时双向写阻塞，用户态暂存数据上限为 128 MiB。此路径用于 Windows TCP，UDP 仍用 WSAPoll。

### DNS 研究范围

[解析器](src/dns/mod.rs)使用显式配置的上游。核心不绑定系统的 53 端口，不修改系统 DNS。下例的回环地址必须有测试用 DNS 服务器。不要使用真实订阅。

~~~text
DNS,127.0.0.1:5353,DUAL
DOMAIN,item.test,DIRECT
MATCH,REJECT
~~~

- DNS 声明写在规则之前，每份配置至多一条。普通上游使用 IP 和端口，IPv6 用方括号。具名加密 URL 需要 DNS-BOOTSTRAP。A 查询 IPv4，AAAA 查询 IPv6，DUAL 使用同一截止时间并行查询两者，结果按 IPv4 在前排列。TCP 依次尝试地址，UDP 使用首个。只有一个地址族成功而另一族报错时可使用成功结果，本次不缓存。
- 指定解析器失败时不改用系统 DNS。字面 IP、拒绝请求、交给 HTTP 和 SOCKS5 上游的域名不会触发本地查询。Rust 侧可通过 Policy::resolver 调用 resolve。Core::dns_stats 和命令行 dns 提供计数，未启用时返回 None。
- 普通明文查询用独立的已连接 UDP 套接字。查询标识来自 Unix 的 /dev/urandom 或 Windows 的 [BCryptGenRandom](https://learn.microsoft.com/en-us/windows/win32/api/bcrypt/nf-bcrypt-bcryptgenrandom)。校验标识、问题、长度、域名指针和地址所属的别名链。UDP 按 [RFC 1035](https://www.rfc-editor.org/rfc/rfc1035#section-4.2) 限制为 512 字节，截断标志触发同一服务器的长度分帧 TCP 请求。每个地址族最多发起 9 次 UDP 查询以跟随别名，每个报文最多追踪 8 次别名跳转。网络操作共用 2 秒预算。
- 地址缓存共 512 项，其中最多 256 项优先保留复用过的答案，不延长 TTL。其他支持的记录类型另有 64 项缓存。相同名称的并发查询共享结果。正向结果取地址和别名中的最短 TTL，最长一小时。不存在或无该类型的回答需要匹配的 SOA 记录才缓存，按 [RFC 2308](https://www.rfc-editor.org/rfc/rfc2308#section-5) 取 SOA TTL 和 MINIMUM 的较小值，再限制到 60 秒以内。零 TTL 和查询错误不缓存。
- 热更新成功会换用新缓存，失败保留原缓存。自研 DNS 查询返回后若检测到策略已更新，尚未拨出的 TCP 请求会中止。UDP 在 TTL 过期后的下一次发送前刷新，IP 不变时保留原套接字。已建立的 TCP 隧道不受影响。
- 本地支持有限 EDNS 处理，尚无 DNSSEC 验证。仅支持研究配置的 ASCII 域名格式，国际化域名需预先编码。解析器不能独立验证上游回答的真实性。
- 运行 cargo test --offline --locked --release --test dns -- --show-output 可查看 DNSBENCH。测试用合成数据依次测量 512 个不同域名的本机 UDP 查询，再做 16384 次缓存命中查询，最后加入第 513 个域名检查淘汰。数字包含计时器与结果对象创建开销，未测外网递归延迟。

### 加密 DNS

以下两行各自代表一份配置的第一行，不能同时使用。地址是测试占位符。必须给出上游的数值地址、端口和证书域名，DoH 还要提供路径。先用数值地址建连，域名用于 TLS 的服务器名称、证书校验和 HTTP Host，避免引入额外的引导解析。

~~~text
DNS,127.0.0.1:8853,DUAL,DOT,resolver.test
DNS,127.0.0.1:8443,DUAL,DOH,resolver.test,/dns-query
~~~

- [Rust](src/dns/secure.rs) 负责查询、应答、别名、缓存、超时和错误处理。使用 [DoT 长度分帧](https://www.rfc-editor.org/rfc/rfc7858#section-3.3) 或 [DoH POST](https://www.rfc-editor.org/rfc/rfc8484#section-4.1)，DoH 使用 HTTP/1.1、零查询 ID 和 application/dns-message，接受 200 响应及明确长度或 chunked 分帧。拒绝重定向、冲突长度和压缩，校验分块扩展和尾部字段。响应头和分块元数据共限 16 KiB，单个 DNS 回复至多 65535 字节。
- DoH 缓存从 DNS TTL 扣除 [Age](https://www.rfc-editor.org/rfc/rfc8484#section-5.1)，识别 no-store、no-cache 和 max-age=0。没有通用 HTTP 缓存。热更新时丢弃旧缓存。每个解析器最多保留 4 条空闲连接。再次取用时淘汰空闲 15 秒以上的连接。允许合并已排队的同上游问题。DoT 按 ID 和问题匹配，DoH 在确认连接可复用后按响应顺序匹配，校验后才归还。收到 Connection 关闭指示、异常分帧或多余数据会关闭连接。复用时若对端已关闭且未读到任何响应字节，允许重建一次，所有操作与别名跟随共用 2 秒预算。尚未实现 HTTP/2 或 HTTP/3。部分只接受 HTTP/2 的服务无法使用。
- 由宿主实现 DnsTls 接口并调用 Policy::compile_with_tls，Core::apply_policy 更新已编译策略。C 接口为 [weave_lab_apply_tls_v2](bridge/weave_lab.h)，回调表在调用时复制，函数与其宿主对象须至少保留至 stop 完成。新增 write 回调，单条连接交由不同 Rust 工作线程依次使用，不同连接可能并行。应用须保持库和回调加载到工作线程退出。独立 Rust 命令行没有 TLS 宿主，传统 compile、reload、weave_lab_apply 也不会自动获取宿主。缺少 TLS 接口时加密配置编译失败。指定加密上游失败时不回落明文或系统 DNS。
- [Windows](bridge/DnsTls.cs) 使用 .NET SslStream，[macOS](bridge/DnsTls.swift) 使用 Network.framework 和 SecTrust，[Android](bridge/DnsTls.java) 由 JNI 连接到 SSLSocket。实验宿主校验服务端证书链和域名。Python 在本地生成短期测试证书，测试根只在探针内生效，测试结束即释放，不修改系统信任库。Linux 的 TLS 夹具由 Python 标准库提供。未测公网服务、企业代理或真实 VPN 环境。Android 的套接字超时限制单次读取，严格的端到端中断仍受平台握手和调度影响。
- [加密测试](validation/encrypted.py) 通过回环测试端点检验真实 TLS、A 和 AAAA、TCP 和 UDP、缓存、错域名、不受信任的根和无回复。Android 通过 adb reverse 和模拟器宿主地址分别访问本机夹具，证书域名和报文校验不变。验证通过需要宿主和服务器两端的请求数完全一致。只有测试进程可调用 weave_lab_probe_tls_v2，它会做断言、切换策略和停止实例。

### UDP 研究范围

- 按 [RFC 1928](https://www.rfc-editor.org/rfc/rfc1928#section-7) 使用 SOCKS5 UDP ASSOCIATE，控制连接关闭时释放关联。每个关联有独立的回环端口，限定来源 IP 和声明的端口。端口为零时采用首个允许转发的数据报的来源端口。分片、截断、非法地址等数据报丢弃。
- 每个关联只用一个线程，事件就绪后处理数据。每个直连目标或 SOCKS5 出口占一条路径，最多 32 条，空闲 60 秒回收。数据报无需按请求顺序应答。开新路径或刷新时上游握手和域名解析仍可能阻塞当前关联。
- 支持 UDP 直连、拒绝和 SOCKS5 上游。HTTP 出口不承载 UDP。上游必须返回与配置相同的 IP 或未指定 IP，不接受另一个地址的中继。上游失败仅记错误。数据报事件处理前会读取最新配置，发现策略变化时丢弃原路径和未处理的旧回复。已经发出的数据无法撤回。
- NETWORK 规则可匹配 TCP、UDP，AND 仅识别下例中网络类型与端口的组合。route 默认按 TCP 查询，route_network 接受显式协议。stats 中 udp_sent 和 udp_received 为已转发的请求和回复数，udp_dropped 和 udp_errors 分别记录主动丢弃和转发错误。

## 本地验证

使用 Rust 1.85 或以上版本。以下命令在本目录运行。

~~~sh
cargo fmt --check
cargo clippy --offline --locked --all-targets -- -D warnings
cargo test --release --offline --locked --all-targets
cargo build --release --offline --locked --bins --examples
# Linux 本机加密接口验证，需要 Python 3 和 OpenSSL 命令行
python3 validation/encrypted.py
cargo run --release --offline --locked -- validation/loopback.rules
~~~

仅检查配置而不启动监听时，使用标准输入（不接受文件路径参数）：

~~~sh
printf 'MATCH,REJECT\n' | cargo run --release --offline --locked -- --check
~~~

成功仅输出 CHECK_OK 并退出。无效输入或配置以非零状态退出，仅报告固定摘要或行号，不回显内容。检查与独立命令行使用同一编译器，不发起 DNS 查询或监听；缺少宿主 TLS 回调的加密 DNS 配置仍被拒绝。输入最多 8 MiB，不表示三端产品已完成配置兼容性验收。

程序打印 READY 和系统分配的地址，也可在文件名后指定端口。研究命令行可以在端口后提供 1 到 8 的 TCP 转发线程数，如 weave-core validation/loopback.rules 0 8。线程数后可附加容量，如在 Windows 上运行 weave-core validation/loopback.rules 0 4 512。线程数不能超过容量。标准输入支持 stats、dns、reload 和 stop。关闭标准输入也会停止。stats 的字节数只累计正常结束的双向会话。测试文件只允许 IPv4 和 IPv6 回环目标。

### 研究配置

输入是三端已经能生成的部分 Mihomo 规则文本，另加本实验的命名出口声明。每行一条，UTF-8 编码，逗号分隔，字段两端空白去除，不支持转义。最多 8 MiB，规则须在前 100000 行内，单条最多 2048 字节。出口声明置于规则前，地址必须是 IP 和端口。最后一条必须为 MATCH。未知类型、未定义出口和缺少最终规则都会报错。

~~~text
SOCKS5,local,127.0.0.1:1080
HTTP,fixture,127.0.0.1:8080
SELECT,出口,local,fixture,REJECT
AND,((NETWORK,UDP),(DST-PORT,443)),REJECT
NETWORK,UDP,local
DOMAIN,one.invalid,出口
DOMAIN-SUFFIX,lab.invalid,fixture
DOMAIN-KEYWORD,blocked,REJECT
DST-PORT,3478-3479/19302-19309,REJECT
IP-CIDR,127.0.0.0/8,DIRECT,no-resolve
IP-CIDR6,::1/128,DIRECT,no-resolve
MATCH,REJECT
~~~

SELECT 默认首个成员，支持前向引用和嵌套，拒绝循环。Core::select 和 Tun::select 会撤销旧 UDP 路径，保留已建立的 TCP、正在解析的请求、缓存和 TLS 连接。规则重载会重置选择。网络和信任配置不变时，reload_rules 保留相同端点的 TLS 连接，清空答案。网络或信任变化时应使用新策略调用 apply_policy。

DNS-BOOTSTRAP 只负责解析加密服务名。TCP 建连失败时可在原预算内尝试一个不同地址。证书失败、发送后出错和异常响应不会触发切换。下例需提供 TLS 回调和本地测试服务。

~~~text
DNS-BOOTSTRAP,127.0.0.1:8853,A,DOT,resolver.test
DNS,https://resolver.test:8443/dns-query,DUAL
DNS-POLICY,+.dot.test,tls://resolver.test:8853,A
DNS-REAL,+.real.test
DNS-HOST,fixture.test,127.0.0.1
MATCH,REJECT
~~~

SOCKS5 声明可额外接两个非空的合成认证字段，各不超过 255 字节。IP 规则仅匹配字面 IP，必须明确写 no-resolve。整份订阅或 YAML 需要先在上层转换，不能直接传入。

显式 `CLASH-DOMAIN,pattern,exit` 用于宿主已读取、校验的 domain 规则集条目：普通域名只匹配完整名称，`*.` 只匹配一级子域，`.` 匹配任意严格子域，`+.` 包括本域及各级子域。规则仍按原先后顺序匹配；未支持内部/裸通配符、数值地址或尾点模式。这是独立的明确类型，不改变旧的 DOMAIN-SUFFIX 或 DNS-POLICY 选择器语义，不下载/读取提供者文件。Rust 宿主可进一步使用 `Policy::compile_materialized`（或带原有 TLS 回调的 `compile_materialized_with_tls`），传入已由宿主取得并验证的只读 domain / literal IP-CIDR 列表，不提供 URL 或文件路径。domain 引用使用 `RULE-SET,name,exit`，IP 引用必须加 `no-resolve`；未知或类型不符、缺失出口、无效条目、空集合均拒绝。上限是 32 集、单集 100000、合计 200000 条且条目字节合计不超过 8 MiB。同一不可变集合后续重复引用由首次匹配规则支配，不重新展开。默认独立命令行及旧 C ABI 不接收这些 typed sets，仍拒绝没有材料的 RULE-SET；classical/geo/process、隐式解析和完整 YAML 尚不支持。

### 嵌入测试

嵌入宿主只验配置时可调用 weave_lab_check_v1 或 weave_lab_check_tls_v2，返回 0 表示有效，正数表示首个无效行号，-1 表示输入缓冲区不可用。只借用有效的 UTF-8 字节和可选合法回调表，不调用回调、不启动监听、不变更现有实例，也不回显配置。加密 DNS 配置需要有效 v2 回调表，与实际 apply 编译语义一致。检查不是任意指针安全边界，宿主须提供可读有效缓冲区和有效函数指针。

Rust 入口是 Policy 和 Core。跨语言实验独立在 [weave_lab.rs](examples/weave_lab.rs)，通过 [C 接口](bridge/weave_lab.h) 传入一段只在调用期间借用的 UTF-8 字节。每个加载库有一个实例。首次 apply 返回回环端口，再次调用在原端口热更新。主程序应在后台线程调用，并在退出时 stop，保持库加载至进程退出。

[研究工作流](../../.github/workflows/weave-core-lab.yml) 只监听 research/weave-core-rust 的研究代码推送，只有读权限。Windows x64 用 C#，macOS ARM64 用 Swift，Android API 35 x86_64 模拟器通过 Java 和 JNI 加载，Linux x64 使用 C。Android 同时用 NDK 29 为 ARM64 编译。每个平台单独执行策略测试、TCP 与 UDP 传输测试和语言接口检查。普通接口测试只允许内核自己的回环端口直连。宿主建立一层隧道后切换到拒绝策略，提交无效配置并确认被拒。再通过原隧道发出第二个请求，半关闭发送方向，核对新策略返回的 403 和流结束。Android 运行环境是模拟器的应用运行时，未安装 Weave APK。

### 与上一版及 Mihomo 同机对照

在 Linux x64、macOS ARM64 或 Windows x64 上，先构建本目录的程序和示例。以下命令使用 Bash，在仓库根目录下的独立位置提取上轮 research.5 的研究代码。路径必须为空，当前仓库需要包含指定提交。Windows 将 python3 换成 python 即可。

~~~sh
previous=../../.weave-previous/native/weave-core
mkdir -p "$previous"
git archive 06486b72bf763a0782d1c99df50d2366bd095936 -- . | tar -x -C "$previous"
cargo build --offline --locked --release --bin weave-core --manifest-path "$previous/Cargo.toml"
python3 validation/compare.py
~~~

脚本下载并校验 [Mihomo v1.19.35](https://github.com/MetaCubeX/mihomo/releases/tag/v1.19.35) 官方归档，校验值固定在脚本中。Android 用同版本官方独立程序。测试流量仅在回环传输，无外部测速服务。

1. 本轮 Rust 和 Mihomo 分别充当上游和下游，通过 SOCKS5 CONNECT、UDP ASSOCIATE 和 HTTP CONNECT 六次交换数据并核对响应。
2. 同机对照四种配置，依次编号为默认 Rust、Mihomo、上一版 Rust、额外线程配置。Windows 和 macOS 用 2 线程默认配置和 4 线程对照，其他平台用 4 线程默认配置和 8 线程对照。四轮分别按 1243、2314、3421、4132 的顺序运行，每次启动独立进程，平衡先后顺序。各组加载相同的 10000 条合成域名后缀规则、一个 IPv4 回环网段和兜底拒绝。Mihomo 设置 GOGC=50，DNS 服务和进程识别关闭。数据请求都匹配 IP 规则。
3. 监听后和 32 条隧道建立后各等 750 毫秒，记录代理进程的常驻内存。Windows 读取工作集，macOS 使用 ps 的 RSS，Android 和 Linux 使用 VmRSS。8 次预热后独立测 80 次从 TCP 连接到收到首个 5 字节回声的时长。
4. 32 条隧道中的 8 条并发收发，每条核对 1024 个 64 KiB 块。吞吐量只计发出的 512 MiB，计时包括回传与内容校验。全部关闭后等 750 毫秒再测内存。日志中的 RESULT 行逐轮列出原值。
5. 另建 128 条隧道，等 750 毫秒记录内存和进程总线程数。依次轮流发 1024 次 1 KiB 回声，得到单个请求的往返分位数。随后每批在所有连接上各发一个 64 KiB 数据块并核对回声，共 64 批合计 512 MiB。再次测量全部连接仍打开时的常驻内存。CAPACITY 行列出两次读数、线程数、延迟和批量吞吐。
6. 关闭 TCP 隧道，等 750 毫秒，在同一进程打开 16 个 UDP 关联。各关联完成 1 次预热并测内存，再对单关联做 1024 次顺序回声，最后并发 16 组各 256 次。每次比对来源、序号与完整的 1200 字节载荷。DATAGRAM 行的速率是并发阶段每秒完成的回声数，每个关联最多有一个请求在等待回复。

不同系统的内存口径各异，只在同机同轮比较。所有读数是采样值，未覆盖传输峰值。此测试仅覆盖明确的 TCP 和 UDP 子集，无法推断全协议内核、TUN 或整机性能。


### 高并发和持续负载

- Windows 执行 python validation/compare.py --scale。每次建立 512 条隧道，分 8 组同时读写，每组 64 条连接，每条传输 64 个 32 KiB 块。每一轮每个内核单向计 1 GiB，逐块校验全部回声。4 轮按 AB、BA、BA、AB 交替，A 为本版 4 线程，B 为 Mihomo。这个负载与 128 条顺序分批写入场景的并行程度、块大小都不同。
- Windows 执行 python validation/compare.py --sweep，或在研究分支提交说明中使用 [sweep]。以 1、2、3、4、8 个转发线程和 Mihomo 共 6 种配置重复 128 条测试 6 轮，平衡各自运行位置。
- 研究分支提交说明带 [soak] 时在独立的 Windows、macOS 和 Android 作业各运行 1800 秒。本机可在构建后运行 target/release/examples/compare --soak target/release/weave-core target/soak 1800，最后一个目录参数应为尚不存在的目录。维持 120 条 TCP 隧道和 4 个 UDP 关联，每批逐一核对回声。约每秒建立一条短连接，使用 TTL 为零的本地普通 DNS 查询，每 15 秒热更新。每分钟采集独立内核进程内存、线程数和业务计数。停止前等待所有会话清零，核对完成数、错误数和 UDP 收发。整个作业失败时不会把部分采样当成通过。
- 提交说明带 [wide] 时，Windows 分别用默认配置和 512 容量配置持续运行 900 秒。后者使用 4 个转发线程。长驻 507 条 TCP 和 4 个 UDP 关联，剩余一个位置循环处理短连接，记录工作集、进程私有提交内存、线程数和句柄数。通过 --soak-512 可在 Windows 复现。
- 提交说明带 [tls-load] 时，平台语言测试在基本加密用例后执行 900 轮。每 30 轮交替更新 DoT 和 DoH 策略，每轮解析两个域名，各查 A 和 AAAA，再检查一次命中。每轮通过两次 TCP 建连和一次 UDP 回声核对结果。一次完整测试额外发出 3600 条加密 DNS 查询。在 Linux 可执行 WEAVE_TLS_CYCLES=900 python3 validation/encrypted.py。此负载与普通 DNS 的 30 分钟混合测试分开计时。

### 三端分段稳定性测试

[独立测试](../../.github/workflows/weave-core-endurance.yml)在研究分支通过 [trial] 或 [endurance] 触发混合代理长测。前者每端预检 60 秒，后者在各端串行执行 5 段，每段 17280 秒，目标为每端累计 24 小时。由于[托管作业时限](https://docs.github.com/en/actions/reference/limits)，各段使用新机器和新进程，不能验证单进程跨 24 小时的资源增长。Android 使用 API 35 x86_64 模拟器，另行编译 ARM64。

每段在同一机器上同时运行两份实例。第一份持续核对 120 条 TCP、4 个 UDP 关联、短连接、普通 DNS 和热更新，并每分钟记录该进程内存。第二份对接宿主 TLS，分别验证两种协议的证书和超时，再每秒解析两个新域名并验证缓存，按 30 轮切换协议。两份工作负载的重叠时间只计一次。仅计入同时出现 SOAK_OK、TLS_FIXTURE 和 ENDURANCE_OK 且作业通过的完整段。独立进程的内存采样不含宿主 TLS 或模拟器开销。

[device-trial] 和 [device-day] 分别运行真实适配器的预检和分段长测。仅计入通过并含 DEVICE_LOAD_OK 的完整段，核对服务端查询量、耗时和采样。不同负载、版本和并行作业独立计时。早期版本结果不能证明当前提交的稳定性。
