# Weave Next for Android v0.8.30

## 修复

- 订阅对比在后台节点投影尚未完成时保留其选择；已删除的节点只在新列表确认后移除。
- 订阅资料导入、备份读取、规则保存及代理状态展示保留明确的失败和取消语义。
- 连接规则摘要截断不拆开 UTF-16 代理对；线路测量、节点余量展示和编辑状态处理更加一致。

## 改进

- 减少订阅地址、流量余量、节点倍率和排序筛选中的重复处理。
- 单订阅无需进行跨订阅重复节点扫描；多订阅比较保留原参数匹配规则。
- 连接流量标签直接生成，节点记录减少临时字符串处理；连接历史解码减少中间对象，版本更新列表的比较避免了重复正则解析。

## Fixes

- Subscription comparison retains selections while the background node projection is pending; removed nodes are discarded only after the new list resolves.
- Subscription import, backup reads, rule saving and proxy state retain explicit failure and cancellation behavior.
- Connection rule summaries do not split UTF-16 surrogate pairs at the display boundary; measurement, node allowance and editing state remain consistent.

## Improvements

- Reduce repeated work in subscription addresses, remaining traffic, node multipliers and sort/filter operations.
- Single-provider lists avoid cross-provider duplicate scanning; multi-provider comparison retains the existing parameter-matching rules.
- Generate connection traffic labels directly, reduce temporary work in node records, and reduce intermediate objects when decoding the connection history, and avoid repeated regular-expression parsing when ordering release versions.
