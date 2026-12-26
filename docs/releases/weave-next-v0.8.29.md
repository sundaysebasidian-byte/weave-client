# Weave Next for Android v0.8.29

## 修复

- 大额流量限额的八成提醒不再发生整数溢出；累计使用量达到上限时保持饱和。
- 忽略控制器中缺失、无效的计数，不把它当成新基线；应用重装或 UID 变更后重新建立基线。
- 连接归属的重试缓存仅用于 UDP；TCP 源端口复用时不会继承旧连接的应用身份。重复读取旧的中断记录不再覆盖最近一次中断。
- 应用连接关闭校验当前帧的归属、端点和重复连接 ID；歧义数据不会触发关闭。
- 自动连接仅累计离线等待时间，不计入正在运行的连接尝试；测速拒绝不合法的服务器端口。

## 改进

- 应用限额聚合、连接流速计算、流量计数与归属缓存减少临时对象和重复计算。
- 应用状态只解析一次归属快照；网络状态列表复用不可变结果，单网络排序与首选线路的路由扫描减少重复处理。
- 普通日志脱敏减少不必要的字符扫描，仍保留敏感内容检测。

## Fixes

- Large quota warning thresholds no longer overflow; cumulative usage saturates at the supported maximum.
- Missing or invalid controller counters do not establish new baselines; UID changes rebuild the baseline.
- The ownership retry cache applies only to UDP; a reused TCP source port cannot inherit another connection’s app identity. Re-reading an old interruption does not replace the latest interruption.
- Closing app connections checks current-frame ownership, endpoint and duplicate IDs. Ambiguous data cannot trigger a close.
- Automatic connection counts only offline waiting, not in-progress connection attempts; speed testing rejects invalid endpoint ports.

## Improvements

- App limit aggregation, connection speeds, traffic counters and owner caches reduce temporary objects and repeated work.
- App status uses one identity snapshot; network lists reuse immutable snapshots, with less repeated single-network ranking and preferred-route scanning.
- Plain log redaction avoids unnecessary character scanning while preserving sensitive-data detection.
