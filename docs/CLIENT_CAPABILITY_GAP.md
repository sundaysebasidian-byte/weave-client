# 客户端能力差距

基线：Android 0.8.12（2026-12-24）。对照公开的 Mihomo 能力、v2rayNG 说明和 Karing 官方功能列表，
只记录在代码里核对过的能力。每项能力的实现边界见 [Android 能力矩阵](ANDROID_FEATURE_MATRIX.md)。

| 能力 | Weave 当前状态 | 仍有的差距 | 优先级 |
| --- | --- | --- | --- |
| 可靠性 | 前台 VPN、热重载回滚、换网恢复、断开后立即重连、开机重连（可选）、系统 Always-on 与断网保护入口 | 休眠、切换网络、节点失联、内核崩溃和隧道失效已在模拟器上反复测试；各品牌真机、开机和 100 次重连还没有完整记录 | P0 |
| 订阅格式 | Clash YAML、URI/Base64、sing-box JSON、Xray/V2Ray JSON（含多份配置列表）、SIP008、WireGuard 与 AmneziaWG 配置、OpenVPN `.ovpn`；单个节点有问题时跳过它并说明原因 | 厂商自定义扩展字段仍需逐个来源补测试样本；OpenVPN、MASQUE 和 Tailscale 只确认内核接受配置，没有账号做真实连接 | P1 |
| 节点与策略组 | 手动选择、最低延迟、故障切换、负载均衡；跨订阅自定义组、成员筛选、嵌套组和 `dialer-proxy` 链式代理；参数完全相同的跨订阅节点可只测试一份 | 只作用于跨订阅自动选择，自定义组不去重 | — |
| 分流规则 | 按应用、域名、IP、端口、网络类型和逻辑组合；远程规则集、命中解释、冲突与遮挡提示、Clash 规则导入；六类海外服务可分别指定出口；可编辑的配置覆写 | 服务分类固定为六类，不能自建；覆写不接受 TUN、监听端口、控制接口和远程 `rule-providers` | P2 |
| DNS | DoH、DoT、DoQ（自定义地址）、广告与家庭过滤、fake-IP、按域名指定解析服务或自定义加密地址、私有 Hosts | 没有完整的 DNS 规则编辑器 | P2 |
| 观测与诊断 | 连接列表与关闭连接、已结束和失败请求记录、DNS 查询记录、规则命中统计、一键排查、脱敏诊断报告、内核日志、流量日历、按应用和去向统计、节点质量历史、自定义测速地址；线路对比、上传和下载测速、UDP/QUIC/NAT、TLS 证书、路由跟踪和 MTU；应用联网限制和流量限额、节点异常提醒、稳定性周报和月报、按应用抓包、内核内存占用 | 代理内部的路由和 MTU 测不到 | P2 |
| 订阅管理 | 排序、关键词隐藏、换址、回退和删除撤销、单独设置 User-Agent 和代理重试、手动与定时更新、按来源建议或指定间隔合并调度、后台更新失败后提前重试、更新通知、到期和余量提醒、更新预览、加密备份、WebDAV 定时同步、局域网互传 | 重试时间由系统调度，省电模式下可能推迟 | — |
| 热点共享 | 热点直连（设备连上热点即经过 Weave，可指定出口、限速、阻止设备）、代理接入 | 热点直连需要 Android 13+ 和 Shizuku 或 root；不能按设备分出口 | 各厂商真机验证 |
| 离线策略 | 策略包支持 SHA-256 和可选的 Ed25519 签名；远程规则集可固定发布者的 P-256 公钥，除经典规则外可每日自动更新 | 没有集中管理公钥的界面，也没有策略包编辑器 | P2 |
| 性能依据 | 导入、规则解析和搜索有电脑上的基准测量 | 没有同设备、同节点的长期耗电与内存对照，不宣称比其他客户端更省电 | P1 |

## 实施顺序

1. P0：完成可靠性的真机记录。
2. P1：与 CMFA、sing-box 做 24 小时耗电、内存、切网和重连对照；继续补订阅格式样本。
3. P2：其余差距按用户反馈安排。

## 公开对照来源

- [Mihomo API](https://wiki.metacubex.one/en/api/)
- [Mihomo proxy-groups](https://wiki.metacubex.one/en/config/proxy-groups/)
- [Mihomo DNS](https://wiki.metacubex.one/en/config/dns/)
- [v2rayNG README](https://github.com/2dust/v2rayNG)
- [Karing README](https://github.com/KaringX/karing)
- [Karing Quick Start](https://karing.app/en/quickstart)
