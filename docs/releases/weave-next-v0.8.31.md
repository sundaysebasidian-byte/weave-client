# Weave Android v0.8.31

## 修复

- 地理数据更新无法取得本次专用暂存路径时立即停止，不覆盖不属于本次操作的文件；无效时钟不再使连接历史误删已有记录。
- Karing 备份遇到暂时未返回数据的文件提供器时仍可继续读取，并正确响应取消；普通备份在读取期间取消时不再误报读取失败。
- OpenVPN 导入拒绝未闭合的内联配置块，避免把不完整内容当作有效配置。
- 规则集名称的长度边界不再拆开 UTF-16 代理对；同名应用的路由列表按包名稳定排列。
- 连接监控任务结束后不再由旧任务触发后续回调；订阅刷新正确区分取消、失败及已提交的更新。
- 关闭 Weave Share 引导页会关闭监听器和已接收的连接；切换共享范围会撤销旧连接，监听地址不变时保留监听器，避免不必要的重新绑定。

## 改进

- 减少线路测速的固定节点和观测别名匹配中的临时字符串；不含倍率标记的节点名称不再执行无效的倍率正则匹配。
- 批量识别地区标签时减少重复别名扫描，保留原有旗标优先和地区名称匹配顺序。
- 共享订阅文本解析复用固定链接前缀；批量 Hosts 预览复用分隔规则及固定本地地址集合。
- 策略模块比较一次性计算相同、增加和移除的规则出现次数，保留重复项与原有顺序。
- 网络诊断报告和路由、规则流量统计减少枚举转换、临时对象及重复计数，保留原有隐私边界和统计含义。
- 合并大批量 fake-IP 过滤项时减少重复查找与列表移动；生成自动策略组的节点排除表达式时减少临时字符串，保留原有匹配与转义规则。

## Fixes

- Stop a geodata update immediately if it cannot obtain its own staging path, without overwriting files that do not belong to the operation; preserve the existing connection history when the clock is invalid.
- Continue reading a Karing backup when a document provider temporarily returns no bytes, with cancellation handled correctly. Cancelling an ordinary backup read no longer surfaces as a read failure.
- Reject unclosed inline OpenVPN configuration blocks instead of accepting incomplete content.
- Keep UTF-16 surrogate pairs intact at the rule-set name limit; order app routes with identical labels consistently by package name.
- Retire stopped connection-monitoring jobs without stale callbacks, and distinguish cancellation, failure and committed subscription updates correctly.
- Stopping a Weave Share guide closes its listeners and accepted connections. Scope changes retire old connections; an unchanged bind address retains its listener to avoid an unnecessary rebind.

## Improvements

- Reduce temporary alias strings when identifying the actual node used by a throughput measurement, and skip multiplier pattern matching for names without multiplier markers.
- Reduce repeated region-alias scans in large node lists while preserving the original flag and region-name priorities.
- Reuse fixed link prefixes when parsing shared subscription text and reuse the delimiter pattern and fixed local-address set when previewing Hosts lists.
- Compute ordered rule occurrences, additions and removals in policy-module reviews without rebuilding the same count maps.
- Reduce temporary objects, enum conversions and repeated counting in network diagnostic reports and route/rule traffic totals, preserving the existing privacy boundary and statistics.
- Reduce repeated lookups and list shifts when merging large fake-IP filter lists, and avoid intermediate strings when generating automatic-group node exclusion expressions. Preserve the original matching and escaping rules.
