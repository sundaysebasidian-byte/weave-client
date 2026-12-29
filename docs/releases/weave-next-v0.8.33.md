# Weave Android v0.8.33

## 修复

- DNS 探测核对返回地址与所查询名称的关联，仅将明确匹配的地址或合法别名链作为证据。
- 无法核实设备启动标识时，不再自动恢复旧热点共享会话。
- 后台订阅更新取消或被替换后，停止已失效任务的进度、重试与通知回调，保留已完成的变更记录。
- 运行时对已知应用的损坏分流记录采用受限规则，避免错误放行；无法安全识别的记录中止处理。
- 隧道看门狗重置后，旧探测结果不能覆盖当前观察状态或触发过时操作。
- 服务分类同时检查 IPv4 与 IPv6 路由数据的完整性，避免将部分缺失的目录视为完整。
- 服务目录发布采用串行、分阶段的替换流程，并保留可恢复的上一份目录。
- 关闭自动订阅更新或收紧网络限制时，移除已经失效的重试任务。
- 只有系统通知管理器接受节点警报后，才开始相应的冷却计时；权限或渠道不可用时不误记为已发送。
- 可信局域网记录读取失败时采用受限状态；真正不存在记录时保留原有行为。

## 改进

- 合并已保留的唯一历史流量记录时减少重复索引与分配，保留旧记录顺序和通用回退路径。
- 本地规则排序保留原有匹配顺序，并减少混合条目处理的临时对象。
- 本地规则修订指纹按原UTF-8序列流式计算，减少大批规则的中间字符串分配。
- 诊断日志对固定时间格式使用直接校验，减少无效或正常时间字符串的解析对象。
- 订阅刷新对比在需要移除节点时直接计数协议和名称，减少临时键对象并保留重复项顺序。
- 地区节点选择页直接生成排序后的地区分组，避免中间过滤列表和键值对。
- 按应用排序连接记录时复用已拥有的结果数组，保持稳定排序。
- 连接搜索在重复 UID 的查询中复用精确匹配结果；无关 UID 文本不再重复生成。
- 订阅 YAML 编解码在单次操作内按需复用正则匹配器，减少大量标量解析的分配。
- 单节点分流与共享出口标签采用直接匹配，多节点使用查询内索引，减少临时分组列表。

## Fixes

- Match DNS probe evidence to the queried name through a valid answer or unambiguous alias chain.
- Do not resume a remembered hotspot-sharing session when the device boot identity cannot be established.
- Retire cancelled or replaced scheduled-subscription callbacks, preserving changes already committed.
- Apply a restricted policy to a malformed route for a known app; stop a runtime rebuild when the app identity cannot be safely established.
- Prevent retired tunnel-watchdog observations from updating the current state or dispatching obsolete actions after a reset.
- Include IP routing data in service-catalog completeness checks rather than treating missing IPv4/IPv6 categories as complete.
- Serialize service-catalog publication and retain recoverable previous data during staged replacement.
- Remove obsolete retry jobs when scheduled updates are disabled or network constraints become stricter.
- Start the node alert cooldown only after the Android notification manager accepts the alert; a blocked or unavailable channel is not treated as delivery.
- Fail closed when a trusted-LAN record cannot be read while preserving existing behavior for a genuinely missing record.

## Improvements

- Reduce allocations when merging already retained, unique traffic-history rows; preserve their ordering and the general duplicate-handling fallback.
- Reduce intermediate entries in local-rule ordering without changing matching order.
- Stream the exact UTF-8 local-rule revision fingerprint, avoiding intermediate strings for large sets.
- Parse fixed-format diagnostic log times directly to reduce temporary objects for valid and malformed input.
- Count subscription refresh removals by exact protocol and name without temporary pair keys, preserving occurrence order.
- Build sorted region-picker buckets directly without intermediate filtered nodes and pairs.
- Reuse the owned connection result array when sorting by app while preserving stable ordering.
- Reuse exact repeated-UID query matching within a connection search and skip irrelevant UID formatting.
- Reuse lazy regex matchers within each canonical subscription YAML operation, reducing scalar-processing allocations.
- Scan the single selected route/share label directly and use a query-local index for multiple selected labels.
