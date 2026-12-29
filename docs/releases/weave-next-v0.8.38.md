# Weave Android v0.8.38

## 修复

- 设置返回常规页面时重置对应滚动位置，避免保留不属于当前页面的搜索状态。
- WireGuard 导入严格校验保留字段与全部对端，拒绝错误配置而不悄悄改值。
- 测量运行按实际所有者处理取消与结果，新的一次测量不会被已结束任务覆盖。
- 节点去重按完整结构比较，避免不同配置被错误合并。
- OpenVPN 导入不再把格式错误的显式端口悄悄当作默认端口。
- 判断代理组可用性时，不把拒绝流量或直连占位项当成真实代理节点。
- DNS 诊断校验完整响应框架，避免把缺失或多出的记录当作有效响应。
- Hysteria 导入保留合法端口跳跃范围，拒绝畸形范围而保留其他有效节点。
- 新策略模块校验 IP 网段，历史无效模块仍能查看、停用或移除。
- 局域网共享仅把实际数值地址认定为本地私有地址，不把相似主机名误判为私网。

## 性能

- 减少流量证据识别代理组出口的字符串分配。
- 网络历史按主机归集应用时，对单一拥有者避免分配集合。
- JSON 整数解析避免创建临时数字字符串。
- 订阅用量响应头减少拆分和临时字段。
- XHTTP 标量字段转换避免构造临时配置映射。
- 节点标签校验与恢复减少正则及拆分工作。
- 策略审查使用直接能力计数，减少重复集合处理。
- 运行配置只在确有必要时索引大型节点目录。
- 导入识别节点区域前快速排除普通标题和无关文本。
- JVM 兼容路径处理折行订阅编码时按实际字符数分配，保留原有 Unicode 空白规则。

## Fixes

- Settings resets the scroll position for the proper page instead of carrying over an unrelated search state.
- WireGuard imports validate peer and reserved fields without silently rewriting malformed values.
- Measurement cancellation and results belong to the actual run; a retired run cannot overwrite a newer measurement.
- Node duplicate detection compares the full structure, preventing distinct configurations from being merged.
- OpenVPN imports reject malformed explicit ports rather than treating them as a default.
- Proxy readiness no longer treats rejection or direct placeholders as genuine proxy nodes.
- DNS diagnostics validate the entire response frame, including declared record sections.
- Hysteria imports retain valid port-hopping ranges and reject malformed ranges without dropping valid siblings.
- New policy modules validate IP networks; older invalid modules remain available to inspect, disable or remove.
- LAN sharing only treats actual numeric addresses as private addresses, not similar-looking hostnames.

## Performance

- Reduce string allocations while identifying traffic evidence exits.
- Avoid a temporary owner set for single-application network history entries.
- Parse JSON integers without temporary number strings.
- Reduce temporary splitting and fields in subscription usage headers.
- Avoid temporary configuration maps when converting XHTTP scalar fields.
- Reduce regular-expression and split work in node tag validation and recovery.
- Count policy review capabilities directly instead of repeatedly collecting groups.
- Index large runtime node catalogs only when necessary.
- Exclude unrelated text before checking import node sections.
- Allocate folded subscription compaction by exact retained length on the JVM fallback, preserving Unicode whitespace handling.
