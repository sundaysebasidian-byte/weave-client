# Weave Next for Android v0.8.28

## 修复

- 节点通知不再根据未来时间或已恢复的失败记录发出提醒；故障恢复后清理仍显示的通知。
- 控制器返回的 IP 地址只按数字地址读取，错误地址不会触发系统 DNS，也不会被当成代理连接证据。
- 诊断不再把尚未执行的目标检查当成成功；拒绝格式错误的 IPv6 地址和错误的方括号用法。
- 网络记录不会把未提供域名的连接与未提供域名的查询关联。
- 当天修改流量记录授权后，正在采样的页面重新采用新授权，旧授权下未写入的增量不会带入新记录。
- 极窄的网络记录图表不再绘制负宽度条形；本地证据文件读取始终保留字节上限。
- 自动恢复等待期间发生的网络变化不会被短暂稳定窗口吞掉。

## 改进

- 节点延迟排序、按应用排列连接、日志搜索和域名关联减少重复查询和临时对象。
- 本地证据读取按实际文件长度申请缓冲区；流量记录合并和备份校验减少不必要的复制。

## Fixes

- Node alerts ignore future-dated or recovered failure records and retire visible notifications when a node recovers.
- Controller addresses are parsed numerically. Malformed addresses cannot trigger system DNS or prove that a connection used a proxy.
- A skipped target check is no longer reported as a successful diagnosis; malformed IPv6 literals and invalid brackets are rejected.
- Connections without an observed hostname are no longer attributed to queries without a hostname.
- Changing traffic-history consent during the same day resets live sampling; buffered deltas from the previous permission do not carry over.
- Very narrow record charts avoid negative bar widths, and local evidence reads retain their byte limit.
- Network changes during the automatic recovery settling window are not lost.

## Improvements

- Node-metric and app connection sorting, log searches, and hostname attribution reduce repeat work and intermediate objects.
- Local evidence uses a buffer sized to the file; traffic history merges and backup digest calculations avoid unnecessary copies.
