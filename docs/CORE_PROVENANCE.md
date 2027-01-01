# 原生内核来源锁

Weave 0.3 已携带由锁定源码本地复现的原生内核；`core-lock.properties` 固定构建输入和
四个 ABI 的 SHA-256，避免跟随可变的 `main`、`Alpha` 或 `latest`。

| 输入 | 固定值 |
|---|---|
| CMFA | `7d82b6ca8f35d16db7b19dcf5d6aded4e5f89088` |
| CMFA 版本 | `2.11.38` |
| Weave CMFA 补丁 | `core-patches/cmfa-weave-runtime.patch` |
| 补丁 SHA-256 | 见 `core-lock.properties` |
| Android Weave Share 补丁 | `core-patches/mihomo-weave-share.patch`，SHA-256 见 `core-lock.properties` |
| Mihomo 版本 | `v1.19.35` |
| Mihomo submodule | `af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0` |
| Mihomo commit archive SHA-256 | `d30a404516000f336457e2e06af3b810b9296795e8ec5ff108da38fbb18b5715` |
| Go | `1.26.12` |
| Android NDK | `29.0.14206865` |
| CMake | `3.31.6` |
| build tags | `foss,with_gvisor,cmfa,no_easytier,no_zerotier` |
| 预期 native artifacts | `libclash.so`, `libbridge.so` |
| macOS arm64 Mihomo（`v1.19.35`，Go 1.26.12） | `af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0` |
| macOS arm64 Mihomo SHA-256 | `0f7c51900e138ded9a929a1a70cff6b2c6a2d2b8db3f6caedfe4a014f5c53b9f` |

这些值来自 2026-12-22 对 CMFA 上游源码、submodule tree 和构建插件字节码的核对。Weave
补丁包括：把 Android 已查询到的连接所有者 UID 写入 Mihomo `Metadata.Uid`；
导出只解析、不应用配置的 `validateConfiguration`；在手动健康检查完成后释放跨语言回调
对象；停止把运行时 DNS 配置逐行写入系统日志。Android Mihomo 补丁实现临时共享账户的原生限速与撤销、热点直连的虚拟网卡入口（计量、限速、禁止访问手机回环地址），以及内核 DNS 测试解析路径；另有默认关闭、只在内存中的
请求与 DNS 记录（各最多 500 条，错误只保留类别代码）、按当前规则逐段检查单个目标的排查接口，以及规则命中次数读取；还有只在调用时运行的网络测量接口（线路延迟、上下行速率、UDP/QUIC/NAT、TLS 证书、路由跟踪和 MTU），端点由应用传入；还有按应用抓包接口（文件路径固定在应用私有目录，有大小和时长上限）。这些接口只在应用私有的 Unix socket 上提供。
应用联网限制、流量计数和节点连续失败统计经 JNI 的 `weaveControl` 读写：每次推送整份策略，内核对新连接和已有连接即时判断，不重载隧道；策略无效时保留上一份。节点统计只看应用自己的连接，不发起检测。
构建脚本校验两个补丁的 SHA-256 并确认均已应用。Go
依赖先由 `go.sum` 与 Go checksum database 校验，再以 `GOPROXY=off` 编译。当前桥接层由
Weave 自行维护，只开放配置解析/加载、TUN、socket protect、UID 查询、运行组/健康检查和
流量计数。

macOS 内核与 Android 使用同一个 Mihomo commit，单独记录在 `mihomo.darwin-arm64.commit`，不打 Android 补丁。
可执行文件的 SHA-256 记录在 `core-lock.properties`；不匹配时 macOS 打包脚本拒绝。重建方法：从 Go 模块代理取
`github.com/metacubex/mihomo@v1.19.35`（其 `.info` 给出上述 commit），在模块目录内执行：

```bash
export GOTOOLCHAIN=go1.26.12 CGO_ENABLED=1 GOOS=darwin GOARCH=arm64 GOFLAGS=-mod=readonly
export MACOSX_DEPLOYMENT_TARGET=14.0 CGO_CFLAGS='-O2 -mmacosx-version-min=14.0' CGO_LDFLAGS='-mmacosx-version-min=14.0'
go build -trimpath -tags with_gvisor,no_easytier,no_zerotier \
  -ldflags '-s -w -buildid= -linkmode=external -X github.com/metacubex/mihomo/constant.Version=v1.19.35 -X "github.com/metacubex/mihomo/constant.BuildTime=2026-12-11T16:35:00Z"' \
  -o mihomo .
```

需要在 Apple 芯片的 Mac 上执行，当前文件用 Xcode 16.4（ld 1167.5）构建，两次独立构建的 SHA-256 相同；换 Xcode 版本后哈希可能不同。
自 macOS 0.5.0 起改用系统链接器：Go 自带的链接器不写 chained fixups，`__DATA_CONST` 在启动时就全部变成进程私有内存，
改用系统链接器后这约 5 MB 保持为可回收的文件页。

## 本地复现

先初始化锁定的 Mihomo submodule，并准备 Go 模块缓存。在锁定的工作树应用补丁后执行构建：

```bash
weave_root="$(pwd)"
cmfa_checkout=/path/to/ClashMetaForAndroid
git -C "$cmfa_checkout" apply "$weave_root/core-patches/cmfa-weave-runtime.patch"
git -C "$cmfa_checkout/core/src/foss/golang/clash" \
  apply "$weave_root/core-patches/mihomo-weave-share.patch"
GOPROXY=off bash tools/build-core.sh \
  /path/to/ClashMetaForAndroid \
  /path/to/android-sdk/ndk/29.0.14206865
```

脚本会核对两个 Git commit、补丁及其 SHA-256、Go/NDK 版本，并拒绝未应用补丁或
SHA-256 不匹配的产物。构建参数与 CMFA
1.0.4 构建插件一致：`c-shared`、`-trimpath`、`-s -w`、API 21 clang 以及
`foss,with_gvisor,cmfa,no_easytier,no_zerotier` tags。

`no_easytier` 和 `no_zerotier` 是上游提供的标签。Weave 不提供这两种协议；EasyTier 出站还内嵌一份
Rust 编译的 wasm，带上它每个 ABI 增加约 12 MB，并且要一起分发对应的 Rust 源码。

## 依赖漏洞核对

2026-12-22 用 `govulncheck` 按 Android ARM64 和正式构建 tags 扫描过 `cfa/native`：

- `golang.org/x/crypto` 仍为上游固定的 0.33.0。有公告的 `ssh`、`ssh/agent`、`openpgp` 等包没有编进 `libclash.so`；内核的 SSH 出站使用 `metacubex/ssh`，其中已有密钥交换队列上限。
- Go 标准库的可达公告通过改用 Go 1.26.12 消除。
- `golang.org/x/net` 0.35.0、`golang.org/x/text`、`gobwas/ws`、`andybalholm/brotli` 和 `klauspost/compress` 仍由上游固定，扫描器认为有可达路径，多为恶意服务器可触发的资源消耗。等上游升级，不在补丁里单独改依赖。

## 更新流程

1. 查看两个 commit 间的全部差异，重点检查 JNI、TUN、DNS、下载器、controller 和依赖替换。
2. 对 `go.mod` / `go.sum` 生成依赖清单和许可证报告。
3. 用仓库内脚本从源码构建四个 ABI，禁止上传外部群组提供的 `.so`。
4. 记录每个 ABI 的 SHA-256、ELF build ID、Go build info 和 SBOM。
5. 运行连接、DNS/IPv6 泄漏、包名路由、休眠唤醒和 100 次重连测试。
6. 两名维护者复核后更新 `core-lock.properties`。
7. 按 [`CORE_AND_SUBSCRIPTIONS.md`](CORE_AND_SUBSCRIPTIONS.md) 核对节点字段与新内核是否一致。

联网环境可执行：

```bash
bash tools/verify-core-lock.sh
```

该脚本只验证提交仍由指定 GitHub 仓库公开引用；不能替代源码审计或签名验证。
