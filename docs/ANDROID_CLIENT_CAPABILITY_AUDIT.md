# Android 客户端能力核对（0.8.12，2026-12）

本表区分「内核能解析」「Weave 已接线」「已在真机验证」。不能因为 Mihomo 支持某个字段，就宣称 Weave 对所有来源、协议和配置都完整兼容。Windows 预览版不继承这里的 Android 结论。

| 用户关心的优点 | Weave Android 当前状态 | 尚不能宣称的部分 |
| --- | --- | --- |
| 多协议节点 | Clash YAML 节点由随包 Mihomo 原生解析；常见 URI/Base64、sing-box、Xray、SIP008、WireGuard、AmneziaWG 与 OpenVPN 可转换；单个节点有问题时只跳过它 | 不是「全协议、所有扩展字段」；仍需逐协议测试样本和真机联网回归 |
| 易用选节点与分流 | 订阅→自动/固定节点、跨订阅自定义策略组、按应用直连/阻止/代理、域名/IP/端口规则、远程规则集、规则优先级排序、按服务分类分流、Route Lens 已接入运行配置 | 与完整 Clash 规则文件不等价 |
| Meta 配置可视化 | 节点与 provider 集合会导入；订阅详情可查看原代理组的名称、类型、成员及 provider 引用；可识别的策略组、规则和 DNS 策略能在预览后导入；可用 YAML 覆写生成的配置 | 订阅自带的 `proxy-groups`、`rules`、`rule-providers` 不会自动生效；远程 icon 不自动下载；不能宣传为「完整 Meta 配置适配」 |
| DNS 与隐私 | fake-IP、加密 DoH/DoT/DoQ、国内/海外解析策略、按域名指定解析服务或自定义地址、过滤选项、IPv6 防旁路、实际发包的泄漏检测 | 没有 sing-box 的完整 DNS 规则编辑器；隐私检测不能证明绝对无泄漏 |
| 链式代理 | 已用 `dialer-proxy` 接入设置、策略组和运行配置，支持中间节点与备用入口；同一订阅内的前置代理也会生效 | UDP 型出口经某些入口可能不兼容，需逐个组合验证 |
| 省电与稳定 | 懒测速、前台 VPN、网络切换恢复、事务回滚及首页长期零流量时的分级降频已有实现；不兼容出站转换会在导入阶段拒绝 | 没有同机同节点的长期对照数据，不宣称比 CMFA/sing-box 更省电或更稳定 |
| 同步与导入 | HTTPS/文件/二维码/粘贴、手动与定时更新、选定订阅的加密局域网分享、加密备份和 WebDAV 同步 | 没有 Weave 自营的云同步，也不保证任意客户端数据无损迁移 |
| 热点共享 | Weave Share：热点直连（Android 13+，Shizuku 或 root）、带临时账号的代理接入（最长 7 天，最多 32 个，附设置网页）、可信 Wi-Fi 限定 | 系统对热点流量做地址转换，无法按设备区分出口和流量；厂商改过热点实现的系统可能不支持 |

旧版本已经规范化保存的订阅只保留节点，不可能从本地还原被删去的原代理组；需重新导入或更新源文件才有代理组预览。局域网分享目前传输的是规范化节点内容，不传输这份仅供查看的原配置预览。

## 下一步

1. **可靠性**：在真机上记录休眠、锁屏、开机、切网、内核崩溃和 100 次重连。
2. **性能结论**：固定设备、订阅、节点与流量样本，与 CMFA/sing-box 对照 24 小时前后台耗电、PSS 内存、切网和重连，不用主观体感代替测试。
3. **配置兼容**：逐协议测试扩展字段。

其余差距与优先级见[客户端能力差距](CLIENT_CAPABILITY_GAP.md)。

参考：[Mihomo 代理节点及 dialer-proxy](https://wiki.metacubex.one/en/config/proxies/)、[Mihomo rule-provider](https://wiki.metacubex.one/en/config/rule-providers/)、[sing-box DNS](https://sing-box.sagernet.org/configuration/dns/)、[sing-box Tailscale endpoint](https://sing-box.sagernet.org/configuration/endpoint/tailscale/)。
