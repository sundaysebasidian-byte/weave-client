# Weave Core · Rust 研究原型

本目录独立于三端产品。仅用于一次性实验环境中的 TCP 和 UDP 研究，使用合成配置。研究分支的源码和测试日志公开，禁止提交订阅、真实节点、账号密码、密钥或用户流量。现有应用、默认内核、服务、签名、更新清单和发布工作流均保持原样。

## 能力与边界

- 不依赖第三方 crate。核心仅在系统接口模块使用 unsafe。[ready.rs](src/ready.rs) 调用 Unix poll 和 Windows WSAPoll 等待套接字事件，[darwin.rs](src/darwin.rs) 单独调整 macOS 套接字的发送缓冲区以容纳大数据报。独立命令行和研究动态库均只在 IPv4 回环地址监听。入站无认证，同机的其他进程也可能访问此端口。
- 同一端口识别 SOCKS5 CONNECT 和 HTTP/1.0、HTTP/1.1 CONNECT。支持 IPv4、IPv6 和 ASCII 域名。可直连、拒绝、转给 SOCKS5 或 HTTP CONNECT 上游。SOCKS5 出站支持用户名和密码，协议本身不加密。
- 策略保留第一条匹配的语义。域名按完整标签查表，IP 按已配置的前缀长度查表，关键词和端口范围顺序匹配。代理出口把域名交给上游。只有明确选择 DIRECT 时才调用本机系统解析器。代理失败不切换直连。
- 自动检测同一 TCP 段中握手之后的数据，支持双向半关闭。配置先完整编译，成功后才替换。以请求握手解析完成时读取的策略为准，已经转发的连接不受新规则影响。停止会中断现有连接。
- 命令行和动态库限制 128 条并发连接。Rust 接口的容量参数上限为 256。握手、系统解析和上游连接沿用临时线程，超额连接直接关闭。握手读取和单次阻塞写入有 6 秒超时，系统 DNS 解析时长由操作系统决定。停止等待会话排空有 8 秒上限。
- [TCP 转发](src/relay.rs)默认由最多 4 个线程按连接序号轮流接管。线程在套接字可读、可写、有新连接或写入超时后唤醒，空闲时不轮询。Unix 使用本地套接字对通知，Windows 使用 [I/O 完成端口](src/iocp.rs) 分批接收套接字通知，底层调用封装在 [port.rs](src/port.rs)。每个转发线程接收首条连接后分配 128 KiB 共用缓冲区，每轮每个方向最多读取一次。
- 对端接收过慢时，仅保存该方向未写完的一块并暂停继续读取。另一个方向仍能独立传输，连续 6 秒写入无进展则断开。stats 中 tcp_backpressure 记录需要暂存的次数。若每条隧道都双向阻塞，128 条隧道的暂存数据上限为 32 MiB，另有共享缓冲区、操作系统套接字及其他进程开销。
- 未实现 TUN、VPN 权限接管、加密代理协议、虚拟 DNS、进程识别、完整 Clash YAML、策略组或自动选路。当前不适合替换应用中的 Mihomo。没有测量实际电耗、蜂窝网络切换、长时间待机或真实订阅。

### UDP 研究范围

- 按 [RFC 1928](https://www.rfc-editor.org/rfc/rfc1928#section-7) 使用 SOCKS5 UDP ASSOCIATE，控制连接关闭时释放关联。每个关联有独立的回环端口，限定来源 IP 和声明的端口。端口为零时采用首个允许转发的数据报的来源端口。分片、截断、非法地址等数据报丢弃。
- 每个关联只用一个线程，事件就绪后处理数据。每个直连目标或 SOCKS5 出口占一条路径，最多 32 条，空闲 60 秒回收。数据报无需按请求顺序应答。开新路径时上游握手和系统解析仍可能阻塞当前关联。
- 支持 UDP 直连、拒绝和 SOCKS5 上游。HTTP 出口不承载 UDP。上游必须返回与配置相同的 IP 或未指定 IP，不接受另一个地址的中继。上游失败仅记错误。数据报事件处理前会读取最新配置，发现策略变化时丢弃原路径和未处理的旧回复。已经发出的数据无法撤回。
- NETWORK 规则可匹配 TCP、UDP，AND 仅识别下例中网络类型与端口的组合。route 默认按 TCP 查询，route_network 接受显式协议。stats 中 udp_sent 和 udp_received 为已转发的请求和回复数，udp_dropped 和 udp_errors 分别记录主动丢弃和转发错误。

## 本地验证

使用 Rust 1.85 或以上版本。以下命令在本目录运行。

~~~sh
cargo fmt --check
cargo clippy --offline --locked --all-targets -- -D warnings
cargo test --release --offline --locked --all-targets
cargo build --release --offline --locked --bins --examples
cargo run --release --offline --locked -- validation/loopback.rules
~~~

程序打印 READY 和系统分配的地址，也可在文件名后指定端口。研究命令行可以在端口后提供 1 到 8 的 TCP 转发线程数，如 weave-core validation/loopback.rules 0 8。Rust 接口 bind_with_relays 还要求线程数不超过容量。标准输入支持 stats、reload 和 stop。关闭标准输入也会停止。stats 的字节数只累计正常结束的双向会话。测试文件只允许 IPv4 和 IPv6 回环目标。

### 研究配置

输入是三端已经能生成的部分 Mihomo 规则文本，另加本实验的命名出口声明。每行一条，UTF-8 编码，逗号分隔，字段两端空白去除，不支持转义。最多 8 MiB，规则须在前 100000 行内，单条最多 2048 字节。出口声明置于规则前，地址必须是 IP 和端口。最后一条必须为 MATCH。未知类型、未定义出口和缺少最终规则都会报错。

~~~text
SOCKS5,local,127.0.0.1:1080
HTTP,fixture,127.0.0.1:8080
AND,((NETWORK,UDP),(DST-PORT,443)),REJECT
NETWORK,UDP,local
DOMAIN,one.invalid,local
DOMAIN-SUFFIX,lab.invalid,fixture
DOMAIN-KEYWORD,blocked,REJECT
DST-PORT,3478-3479/19302-19309,REJECT
IP-CIDR,127.0.0.0/8,DIRECT,no-resolve
IP-CIDR6,::1/128,DIRECT,no-resolve
MATCH,REJECT
~~~

SOCKS5 声明可额外接两个非空的合成认证字段，各不超过 255 字节。IP 规则仅匹配字面 IP，必须明确写 no-resolve。整份订阅或 YAML 需要先在上层转换，不能直接传入。

### 嵌入测试

Rust 入口是 Policy 和 Core。跨语言实验独立在 [weave_lab.rs](examples/weave_lab.rs)，通过 [C 接口](bridge/weave_lab.h) 传入一段只在调用期间借用的 UTF-8 字节。每个加载库有一个实例。首次 apply 返回回环端口，再次调用在原端口热更新。主程序应在后台线程调用，并在退出时 stop，保持库加载至进程退出。

[研究工作流](../../.github/workflows/weave-core-lab.yml) 只监听 research/weave-core-rust 的研究代码推送，只有读权限。Windows x64 用 C#，macOS ARM64 用 Swift，Android API 35 x86_64 模拟器通过 Java 和 JNI 加载，Linux x64 使用 C。Android 同时用 NDK 29 为 ARM64 编译。每个平台单独执行策略测试、TCP 与 UDP 传输测试和语言接口检查。接口测试只允许内核自己的回环端口直连。宿主建立一层隧道后切换到拒绝策略，提交无效配置并确认被拒。再通过原隧道发出第二个请求，半关闭发送方向，核对新策略返回的 403 和流结束。Android 运行环境是模拟器的应用运行时，未安装 Weave APK。

### 与上一版及 Mihomo 同机对照

在 Linux x64、macOS ARM64 或 Windows x64 上，先构建本目录的程序和示例。以下命令使用 Bash，在仓库根目录下的独立位置提取上一轮研究代码。路径必须为空，当前仓库需要包含指定提交。Windows 将 python3 换成 python 即可。

~~~sh
previous=../../.weave-previous/native/weave-core
mkdir -p "$previous"
git archive 117935a3ce26a00c490a0ee9c6bf68d360c17f45 -- . | tar -x -C "$previous"
cargo build --offline --locked --release --bin weave-core --manifest-path "$previous/Cargo.toml"
python3 validation/compare.py
~~~

脚本下载并校验 [Mihomo v1.19.35](https://github.com/MetaCubeX/mihomo/releases/tag/v1.19.35) 官方归档，校验值固定在脚本中。Android 用同版本官方独立程序。测试流量仅在回环传输，无外部测速服务。

1. 本轮 Rust 和 Mihomo 分别充当上游和下游，通过 SOCKS5 CONNECT、UDP ASSOCIATE 和 HTTP CONNECT 六次交换数据并核对响应。
2. 同机对照四种配置，依次编号为默认 4 线程 Rust、Mihomo、上一版 Rust、8 线程 Rust。四轮分别按 1243、2314、3421、4132 的顺序运行，每次启动独立进程，平衡先后顺序。各组加载相同的 10000 条合成域名后缀规则、一个 IPv4 回环网段和兜底拒绝。Mihomo 设置 GOGC=50，DNS 服务和进程识别关闭。数据请求都匹配 IP 规则。
3. 监听后和 32 条隧道建立后各等 750 毫秒，记录代理进程的常驻内存。Windows 读取工作集，macOS 使用 ps 的 RSS，Android 和 Linux 使用 VmRSS。8 次预热后独立测 80 次从 TCP 连接到收到首个 5 字节回声的时长。
4. 32 条隧道中的 8 条并发收发，每条核对 1024 个 64 KiB 块。吞吐量只计发出的 512 MiB，计时包括回传与内容校验。全部关闭后等 750 毫秒再测内存。日志中的 RESULT 行逐轮列出原值。
5. 另建 128 条隧道，等 750 毫秒记录内存和进程总线程数。依次轮流发 1024 次 1 KiB 回声，得到单个请求的往返分位数。随后每批在所有连接上各发一个 64 KiB 数据块并核对回声，共 64 批合计 512 MiB。再次测量全部连接仍打开时的常驻内存。CAPACITY 行列出两次读数、线程数、延迟和批量吞吐。
6. 关闭 TCP 隧道，等 750 毫秒，在同一进程打开 16 个 UDP 关联。各关联完成 1 次预热并测内存，再对单关联做 1024 次顺序回声，最后并发 16 组各 256 次。每次比对来源、序号与完整的 1200 字节载荷。DATAGRAM 行的速率是并发阶段每秒完成的回声数，每个关联最多有一个请求在等待回复。

不同系统的内存口径各异，只在同机同轮比较。所有读数是采样值，未覆盖传输峰值。此测试仅覆盖明确的 TCP 和 UDP 子集，无法推断全协议内核、TUN 或整机性能。
