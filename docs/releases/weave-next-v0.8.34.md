# Weave Android v0.8.34

## 修复

- 已保存的局域网授权范围损坏或类型不正确时，不将其解释为有效授权。
- 正确处理 JSONC 中仅以回车结束的注释，并对空容器执行与普通容器相同的深度限制。
- 流量通知仅在通知管理器接受后去重；权限或渠道不可用时停止仅为通知而轮询，切换显示方式后可正常恢复。
- 根据完整存储内容核对订阅索引，避免损坏记录因长度和边缘内容相同而被误认为已经验证。
- 读取图片二维码时仅打开原提供器一次并建立不可变快照，实际读取量超过20 MiB即拒绝，避免图片变化和超限解码。
- 取消或替换 CMFA 请求后，旧请求不能继续控制当前导入操作。
- 同一供应者的大型节点链改用迭代遍历，避免过深链路触发栈溢出。
- 仅在新应用提醒真正被通知管理器接受后更新提醒记录，权限或通知渠道不可用时保留后续提醒机会。
- 损坏的节点选项不再作为有效默认值参与自动选择；用户明确选择的固定线路保持原有行为。
- 无法读取设备启动标识时，不保存新的限时分流规则；读取恢复后可以正常重试。

## 改进

- 诊断 CSV 直接写入转义后的字段，减少大批记录中的临时字符串。
- 连接规则选择直接匹配现有节点标识，避免构造临时拼接字符串。
- 流量节点目录复用 UUIDv3 摘要处理，保持原有节点身份并减少重复对象。
- 直接遍历配置字段的字符串列表，减少大型列表中的中间对象。
- 保存节点标识时直接计算已有 SHA 摘要格式，减少临时编码和标识字符串。
- 订阅网址中的指定 ASCII 字符直接采用十六进制转义，减少含多个链接的地址中逐字符格式化的分配，并保持原有验证规则。
- 网络报告的延迟与分位数计算使用原始数值缓冲和直接传输分类，减少大量测量记录的分配。
- IPv6 地址与前缀解析复用单一缓冲区，减少大量规则解析的临时数组。
- 请求与DNS记录的图表对真实时间戳直接进行稳定比较，避免排序期间反复装箱，保持相同时间记录的原有顺序。
- 混合固定节点和动态供应者的分组目录只保留所需索引，降低大型目录的重复分配并保持排序与解析语义。

## Fixes

- Reject a malformed stored local-network authorization scope instead of treating it as valid.
- Handle CR-only JSONC comments correctly and enforce the same nesting limit for empty and populated containers.
- Deduplicate traffic notifications only after manager acceptance; stop notification-only polling when delivery is unavailable and resume correctly when display modes change.
- Validate subscription index receipts against the complete stored content instead of relying on matching lengths and edges.
- Open a QR image provider once and decode an immutable snapshot bounded to 20 MiB, preventing inconsistent image reads and oversized decoding.
- Retire cancelled or replaced CMFA requests so stale work cannot control the current import.
- Traverse long same-provider node chains iteratively to avoid stack overflows.
- Advance new-app reminder history only after notification-manager acceptance, retaining eligibility when permission or the channel is unavailable.
- Exclude unreadable node options from automatic selection while preserving explicitly chosen fixed routes.
- Do not save a new temporary routing rule when the boot identity is unavailable; allow the operation to be retried once it is available.

## Improvements

- Append escaped diagnostic CSV fields directly to reduce intermediate strings in large exports.
- Match existing connection-rule node identifiers without constructing temporary concatenated strings.
- Reuse UUIDv3 digest processing within traffic-node catalog construction while preserving existing identifiers.
- Traverse configuration string-list fields directly to reduce intermediate objects.
- Compute the existing persisted node-ID SHA format directly to reduce temporary encoding and identifier strings.
- Escape the designated ASCII characters in subscription URLs directly as hexadecimal, reducing per-character formatting allocations without changing validation.
- Use primitive timing buffers and direct transport classification for network reports and percentiles.
- Reuse a single buffer when parsing IPv6 literals and prefixes to reduce temporary arrays in large rule sets.
- Sort request and DNS plots with direct stable timestamp comparison, avoiding repeated boxing while preserving the order of records with equal timestamps.
- Retain only necessary indexes for mixed fixed-node and dynamic-provider group catalogs while preserving ordering and resolution semantics.
