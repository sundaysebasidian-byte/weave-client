# 客户端能力差距

基线：Android 0.8.2（2026-12-23）。对照公开的 Mihomo 能力、v2rayNG 说明和 Karing 官方功能列表，
只记录在代码里核对过的能力。每项能力的实现边界见 [Android 能力矩阵](ANDROID_FEATURE_MATRIX.md)。

| 能力 | Weave 当前状态 | 仍有的差距 | 优先级 |
| --- | --- | --- | --- |
| 可靠性 | 前台 VPN、热重载回滚、换网恢复、断开后立即重连、开机重连（可选）、系统 Always-on 与断网保护入口 | 休眠、锁屏、开机、切换网络、内核崩溃和 100 次重连还没有完整的真机记录 | P0 |
| 订阅格式 | Clash YAML、URI/Base64、sing-box JSON、Xray/V2Ray JSON（含多份配置列表）、SIP008、WireGuard 与 AmneziaWG 配置；单个节点有问题时跳过它并说明原因 | 厂商自定义扩展字段仍需逐个来源补测试样本；OpenVPN 只能通过 Clash YAML 导入 | P1 |
| 节点与策略组 | 手动选择、最低延迟、故障切换、负载均衡；跨订阅自定义组、成员筛选、嵌套组和 `dialer-proxy` 链式代理 | 跨订阅重复节点只提示，不合并 | P2 |
| 分流规则 | 按应用、域名、IP、端口、网络类型和逻辑组合；远程规则集、命中解释、冲突与遮挡提示、Clash 规则导入 | 没有按流媒体、AI、社交等服务分类的入口；导入 Clash 配置时，不支持的规则会列入忽略数量 | P1 |
| DNS | DoH、DoT、DoQ（自定义地址）、广告与家庭过滤、fake-IP、按域名指定解析服务、私有 Hosts | 按域名指定时只能选内置解析服务，不能填自定义地址 | P2 |
| 观测与诊断 | 连接列表与关闭连接、已结束和失败请求记录、DNS 查询记录、规则命中统计、一键排查、脱敏诊断报告、内核日志、流量日历、按应用和去向统计、节点质量历史、自定义测速地址；线路对比、上传和下载测速、UDP/QUIC/NAT、TLS 证书、路由跟踪和 MTU；应用联网限制和流量限额、节点异常提醒、稳定性周报和月报、按应用抓包 | 不显示内核内存占用；代理内部的路由和 MTU 测不到；不能按应用是否在后台限制联网 | P2 |
| 订阅管理 | 手动与定时更新、更新通知、到期和余量提醒、更新预览、加密备份、WebDAV 定时同步、局域网互传 | 后台更新失败后等下一个周期，不会提前重试 | P2 |
| 离线策略 | 策略包支持 SHA-256 和可选的 Ed25519 签名；远程规则集可固定发布者的 P-256 公钥，除经典规则外可每日自动更新 | 没有集中管理公钥的界面，也没有策略包编辑器 | P2 |
| 性能依据 | 导入、规则解析和搜索有电脑上的基准测量 | 没有同设备、同节点的长期耗电与内存对照，不宣称比其他客户端更省电 | P1 |

## 实施顺序

1. P0：完成可靠性的真机记录。
2. P1：服务分类分流；与 CMFA、sing-box 做 24 小时耗电、内存、切网和重连对照；继续补订阅格式样本。
3. P2：其余差距按用户反馈安排。

## 公开对照来源

- [Mihomo API](https://wiki.metacubex.one/en/api/)
- [Mihomo proxy-groups](https://wiki.metacubex.one/en/config/proxy-groups/)
- [Mihomo DNS](https://wiki.metacubex.one/en/config/dns/)
- [v2rayNG README](https://github.com/2dust/v2rayNG)
- [Karing README](https://github.com/KaringX/karing)
- [Karing Quick Start](https://karing.app/en/quickstart)
