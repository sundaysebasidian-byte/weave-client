# Weave Android v0.8.32

## 修复

- 扫描二维码时，取消读取后不会由旧图片提供器继续提交识别结果。
- DNS over TLS 探测验证证书和目标主机身份；无法证实的结果不再被当作安全结论。
- 已替换或解绑的签名规则更新任务不能覆盖当前规则。
- 只依据可解析的数字 IP 地址判断 DNS 相关泄漏证据，避免把主机名或无效文本视为解析结果。
- 订阅文件导出在打开文档时被取消后，不会继续写入旧目标。
- 关闭自动选择资格的订阅节点不会被误当成自动路由的可用出口。
- 拒绝方括号地址之后附带的无效字符，避免误用默认端口导入不合法的分享链接。
- 自定义 STUN 地址拒绝不属于主机和端口的 URL 装饰，避免错误探测。
- WebDAV 同步按版本隔离待处理的加密备份，只有替换元数据确认保存后才清理旧暂存内容，失败时保留可恢复状态。
- 局域网导入的六位确认码不会把超长输入截断成有效前缀；输入修正后才可提交。

## 改进

- 覆写 Clash 路由时减少唯一索引的重复分配。
- 固定宽度路由表达式改用专用匹配器，减少通用正则引擎的重复开销。
- 订阅变更对比针对单一匹配对象减少临时容器。
- 流量图表直接按原顺序累计横纵轴宽度数据，减少中间映射分配。
- 启动器没有收藏节点时跳过不必要的大目录映射。
- 密集重复分组的历史流量排行使用私有累加器，减少聚合分配；小型或稀疏历史沿用原有路径，输出计数保持独立对象。
- 内核短日志流按需扩充读取缓冲区，减少未使用的字符数组分配。
- 内核的小型响应按需扩充读取缓冲区，减少热点流量和抓包状态查询的临时字节数组分配。
- 清空应用搜索时预分配完整结果列表，保留原有顺序和取消机制。
- 连接监控仅为少量已保存分流规则建立相关应用归属映射，减少无关包名分配。

## Fixes

- A cancelled QR image read cannot continue submitting results from a retired image provider.
- Authenticate the DNS-over-TLS certificate and target hostname; unverified observations do not masquerade as a safe conclusion.
- A replaced or unbound signed-rule refresh cannot overwrite the current rule set.
- Use only parseable numeric IP addresses as DNS leak evidence, rather than hostnames or invalid text.
- Cancelling a subscription export while its document is opening prevents writes to the retired destination.
- Do not treat subscriptions excluded from automatic selection as eligible automatic route exits.
- Reject unexpected suffixes following a bracketed address instead of silently importing a malformed share link with a default port.
- Reject URL decorations in a custom STUN host and port instead of probing an invalid endpoint.
- Isolate pending encrypted WebDAV backups by version. Clear old staging data only after the replacement metadata has been saved, preserving recoverability if saving fails.
- Do not truncate an overlong LAN confirmation code into a valid six-digit prefix; require a corrected input before confirmation.

## Improvements

- Reduce repeated unique-index allocations when applying Clash route overlays.
- Use a bounded dedicated matcher for fixed-width route expressions, reducing general-purpose regex overhead.
- Reduce temporary collections for single-item subscription comparisons.
- Accumulate traffic chart axis widths directly in the original order, avoiding intermediate maps.
- Skip an unnecessary large-catalog mapping when launcher favorites are empty.
- Reduce aggregation allocations for dense repeated-group historical traffic rankings. Small or sparse histories retain the original path, and every emitted count remains a fresh value.
- Grow the core log-reader buffer only as needed, avoiding unused character arrays for short streams.
- Grow buffers for small core responses only when needed, reducing temporary byte arrays for hotspot traffic and capture-status queries.
- Preallocate the complete result when clearing an application search, preserving order and cancellation behavior.
- Limit connection-trace ownership indexes to relevant packages for sparse saved routing rules.
