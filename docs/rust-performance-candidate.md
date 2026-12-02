# Weave Rust 重构候选：验收范围与结果

基线：Weave 0.4.3 主分支 `3f8d6c1a8955382844473ba9d560b7189f006419`。六条独立工作线：订阅、搜索、规则、Android 接入、性能基线、帧内计算。当前补丁未推送、签名或发布。

| 工作负载 | 同主机结果 | 候选策略 |
| --- | --- | --- |
| 大型折行订阅，包含实际 JNI 和字节复制，约 446–624 KB | OpenJDK 21，旧路径约 2.78–3.63 ms，新路径约 1.61–2.05 ms；三次独立进程的速度比约 1.7–1.8× | Rust 实验性开关，默认关闭；仅处理有早期空白且 128 Ki–1 Mi 个字符的完整文档。短文档、普通无折行和节点组件走原有 JVM 路径；错误回退 |
| 2,048 个应用，反复搜索 | 同版本 Kotlin 实现 131→43 µs，约 3.02×；不含输入防抖和渲染 | 保留 Kotlin；使用按需索引、原有顺序与 Unicode 回退。Rust 搜索原型仅供比较，不接入应用 |
| 首页背景三条曲线采样 | 独立复验约 38.46→3.81 ms／12,000 帧，约 10.09×；51,030 个采样点对照 | 缓存静态空间采样，每帧三角函数调用由 291 降至 6（1080 宽度基准配置）。不是整个屏幕的帧率 |
| 同类精确规则的顺序分析 | 256 项合成输入，Rust 上单测算法 86.97→14.92 µs；不是 Android/Kotlin 数字 | 大列表在 Kotlin 使用单次散列。小列表和混合规则保留原路径，附生产单元测试 |

原先把 Rust 放在已经压缩的订阅低层，含 JNI 后会慢约 18–23%；完整文档 A/B 也确认紧凑输入不获益，因此没有默认打开该路径。独立 Rust 解码核心的 8,555 例基准只说明解码段的结果一致，不代表 Android 总延迟。

## 已验证 / 未验证

- Linux JVM：Rust 单元测试、JNI 实际调用和缺库回退、搜索一致性、波形采样、测量工具测试。
- Android NDK 29：四种 ABI 的原生库均已编译并链接，通过 ELF 架构、64 位段对齐和 JNI 导出检查。未验证 APK 打包、设备装载或覆盖升级。
- 完整 Gradle 构建在解析 Android Gradle Plugin 9.2.0 时因构建进程网络不可达停止。没有候选 APK、模拟器/真机滚动数据或 Android 全套测试结果。未达到或证明整机速度 10×，内存和 CPU 负载各减 30% 也未验证。

## 下一步验收

1. 同一个专用 Android 模拟器（再用 120Hz 真机确认流畅度），同配置、相同输入，分别构建基线、候选默认版、Rust 实验版。
2. 使用 `tools/perf/bench.py` 对比导航和连续滑动的 P95/P99 帧时间与超时比例、主进程 PSS 和 CPU；独立核算 VPN 进程。重复冷/热场景，禁止将缺项当 0。
3. 实验版使用 `tools/perf/build_android_rust_archive.sh` 构建 Rust 静态库，按 `archives/<abi>/libweave_subscription_envelope.a` 整理后用 `-PweaveRustSubscriptionArchives=<绝对路径>`。默认构建无需 Rust。分 ABI 校验使用 `tools/perf/verify_native_split.py`。

## Second-round Android verification

On an API 36 ARM64 emulator on Apple Silicon, QR import, first import, routing
UI, profile recovery, and encrypted backup checks passed. Alternating Kotlin
and Rust with Android Bitmap pixel extraction and ZXing recognition gave
median 7.26 ms and 6.67 ms for one synthetic 1536 × 1024 QR. This is not
file-to-screen latency, a phone frame-rate result, or an app-wide speedup.

To reproduce both opt-in kernels, install Rust 1.100.1 with all four Android
targets and use NDK 29.0.14206865. Set ANDROID_NDK_HOME and run
`bash native/qr-luma/build-android.sh /absolute/qr-libs`. For subscriptions
run `tools/perf/build_android_rust_archive.sh` with the subscription
Cargo.toml, each ABI and the NDK path, and copy the matching static archives
under `/absolute/sub-archives/<abi>/`. Pass
`-PweaveRustQrLibraries=/absolute/qr-libs` and
`-PweaveRustSubscriptionArchives=/absolute/sub-archives` to Gradle.
The focused instrumentation arguments `requireRustQr=true` and
`requireRustSubscription=true` guard against silent fallback.

Cold-start observations were sequential and measure first frame, not the
interactive dashboard; no app-wide speed, memory, or CPU claims follow.
