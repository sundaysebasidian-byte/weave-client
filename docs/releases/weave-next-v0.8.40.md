# Weave Android v0.8.40

## 修复（11）
1. 锁定超时仅接受受支持的持久化值。
2. 公共线路追踪要求完整、真实的返回框架。
3. gzip 格式或校验错误归为校验失败；deflate 仅接受一条完整 zlib 数据流。
4. 无默认路由时明确标为未知，不推断泄漏状态。
5. 本地诊断导出失败后可在同一草稿安全重试。
6. 畸形热点出口不会误继承线路。
7. 加密信任记录仅接受明确类型的 Wi-Fi/热点凭据。
8. 损坏跨进程偏好 XML 不发布部分或重复快照。
9. 未知 DNS 来源不冒充远程解析。
10. 节点自动回退必须具备明确布尔同意。
11. 连接主按钮的无障碍动作与真实连接状态一致，不因图标动画产生独立的过时标签。

## 性能（10）
1. 按日期归集流量保留记录。
2. 流量数值解析减少临时字段。
3. 常见规则按准确字面前缀直接处理。
4. 实时连接数字排序降低装箱负担。
5. 节点质量报告用紧凑统计缓冲。
6. 内置服务冲突按首次命中归集。
7. 自定义服务冲突在匹配后跳过无用低层扫描。
8. 转换订阅的 YAML 输出直接写入缓冲。
9. 历史探测文件的数字字段直接读取，保留旧格式兼容。
10. 多订阅重复节点判定复用有界临时缓冲。

## 功能（10）
1. 本地诊断结构化安全摘要。
2. 订阅上次实际更新时间。
3. 按有无实测计数器筛选实时连接。
4. 离线路由判定证据，不执行网络检测。
5. DNS 按远程、本地和未知来源分别筛选。
6. 导出所选日期的流量分类 CSV。
7. 已保存签名规则的实际版本和自身有效期。
8. 显示相邻、确有记录的 Wi-Fi/移动数据切换。
9. 只按当前有效观测基线显示剩余额度。
10. 显示所选更新周期的实际时间窗口和系统约束，不承诺调度时间。

## Fixes
1. Reject unsupported persisted lock timeout values.
2. Require a complete public-route trace response.
3. Treat gzip framing/checksum exceptions as validation errors; require exactly one complete zlib-wrapped deflate stream.
4. Represent missing default-route evidence as unknown.
5. Retry a failed local diagnostic draft without publishing it.
6. Reject malformed persisted hotspot exit policies.
7. Require typed encrypted Wi-Fi/hotspot trust evidence.
8. Reject partial or duplicate snapshots from corrupt cross-process preference XML.
9. Keep unknown DNS source separate from upstream evidence.
10. Require literal Boolean consent for automatic node fallback.
11. Keep the main connection button’s accessible action in sync with connection state, including during glyph transitions.

## Performance
1. Bucket retained traffic by day.
2. Parse traffic numeric fields without temporary field strings.
3. Dispatch recognized classical rules by exact literal prefixes.
4. Reduce boxing in live connection numeric sorting.
5. Use compact node report accumulators.
6. Tally built-in conflicts by first matching category.
7. Avoid lower-tier custom-service lookups once matched.
8. Write converted-node YAML through the output buffer.
9. Read numeric probe-history ranges without losing legacy-format compatibility.
10. Reuse tightly bounded duplicate-node fingerprint scratch storage.

## Features
1. Structured local safety summary for diagnostics.
2. Display the last observed subscription update.
3. Filter live connections by measured-counter availability.
4. Offline route-decision receipt without network access.
5. Separate DNS records by upstream, local or unknown source.
6. Export traffic-class CSV only for the selected date.
7. Show the active signed rule version and its own expiry.
8. Summarize adjacent recorded Wi-Fi/mobile link changes.
9. Show remaining quota only for observed current-period evidence.
10. Show the selected update schedule's time-window eligibility and Android constraints, without promising a dispatch.
