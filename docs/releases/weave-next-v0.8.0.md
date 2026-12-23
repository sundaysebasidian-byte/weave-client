# Weave Next for Android v0.8.0

## 改进

- 订阅里有写错或不支持的节点时，其余节点照常导入，并列出跳过的数量、名称和原因。
- 内核拒绝某个节点时，只排除这个节点，其余节点照常连接；指向它的分流会被阻断，不会改走别的线路。
- 支持导入 SIP008、WireGuard 与 AmneziaWG 配置、多份 Xray 配置组成的列表，以及 Mieru、SSH、Snell 和 WireGuard 分享链接。
- 可粘贴或扫描 v2rayNG、Shadowrocket、Stash、Surge 和 Happ 的导入链接。
- 节点集合支持筛选、改名、参数覆盖和自定义请求头。
- 随包内核升级到 mihomo v1.19.35。

## 修复

- 转换分享链接时，保留证书校验、REALITY 指纹、VLESS 加密、SSR 参数和 SOCKS 登录信息，并启用 UDP。
- 同一订阅内的前置代理现在能生效。
- 同名节点不再被内核丢掉，已保存的分流和分组仍指向原来的节点。
- 断开后马上重新连接，不再没有反应。
- 测速时离开应用，不再误报 VPN 进程已停止；节点较多的订阅不再必然超时。
- 规则集下载失败时，保留已填写的内容并显示原因。
- 备份后改过规则，仍可合并恢复；WebDAV 目录名含中文时能列出备份。
- 慢速网络上，应用内更新不再因总时限反复失败。
- 设备休眠期间到期的定时规则，在亮屏时重新计算。
- 首页、通知和小组件不再把内部分组编号显示为当前出口。
- 名称里写着印度尼西亚的节点，不再显示成印度。

## 性能改进

- 导入 2,000 个节点的 Clash 订阅，耗时中位数从 170 毫秒降到 71 毫秒（电脑上测量）。
- 解析 10 万条规则的规则集，耗时中位数从 147 毫秒降到 33 毫秒（电脑上测量）。
- 全屏页面盖住首页时，暂停首页动画。

## Improvements

- When a subscription contains malformed or unsupported nodes, the rest still import, with the number, names and reasons for those skipped.
- When the core refuses a node, only that node is left out and the others still connect. Routes pointing to it are blocked rather than sent another way.
- Import SIP008, WireGuard and AmneziaWG configurations, lists of Xray configurations, and Mieru, SSH, Snell and WireGuard share links.
- Paste or scan import links from v2rayNG, Shadowrocket, Stash, Surge and Happ.
- Node providers support filtering, renaming, overrides and custom request headers.
- Updated the bundled core to mihomo v1.19.35.

## Fixes

- Converted share links keep certificate verification settings, REALITY fingerprints, VLESS encryption, SSR parameters and SOCKS logins, and enable UDP.
- Dialer proxies within the same subscription now take effect.
- The core no longer drops nodes with repeated names. Saved routes and groups still point to the same nodes.
- Reconnecting right after disconnecting no longer does nothing.
- Leaving the app during a speed test no longer reports that the VPN process stopped, and large subscriptions no longer always time out.
- A failed rule set download keeps what you typed and shows the reason.
- Backups can be merged after rules change, and WebDAV folders with Chinese names list their backups.
- In-app updates no longer keep failing on slow networks because of a total time limit.
- Scheduled rules that come due while the device sleeps are recalculated when the screen turns on.
- Home, notifications and widgets no longer show an internal group ID as the current exit.
- Nodes named for Indonesia in Chinese are no longer shown as India.

## Performance improvements

- Median time to import a Clash subscription with 2,000 nodes fell from 170 ms to 71 ms, measured on a computer.
- Median time to parse a rule set with 100,000 entries fell from 147 ms to 33 ms, measured on a computer.
- Home animations pause while a full-screen page covers them.
