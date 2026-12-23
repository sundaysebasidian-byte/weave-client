# Weave Next for Android v0.8.2

## 改进

- 新增「网络测量」，在「设置 → 诊断」中打开。各项测试只在点按「开始测试」后运行，关闭页面即停止。
- 「线路对比」可同时测试直连和最多 5 个节点的延迟、抖动和失败率。
- 「上传和下载测速」可指定线路和流量上限，也可使用自己的服务器。
- 可检查一条线路的 UDP 和 QUIC 是否可用，以及 NAT 的端口映射是否固定。
- 「TLS 证书检查」显示协议版本、有效期和完整证书链，并列出证书的全部问题。
- 「路由跟踪和 MTU」可查看从本地网络直连网站或节点服务器的路径。代理内部的路径看不到。
- 所选节点未加载时，测量会先自动载入，VPN 会短暂重连一次。

## 修复

- 内核日志暂时没有新内容时，不再误报「无法读取内核日志」。

## Improvements

- Added Network measurements under Settings → Diagnostics. Each test runs only after you tap start, and stops when you close the page.
- Compare latency, jitter and failure rate for a direct connection and up to 5 nodes at the same time.
- Measure upload and download speed on a chosen line, with a data limit or your own server.
- Check whether UDP and QUIC work on a line, and whether its NAT keeps the same port mapping.
- Check a site's TLS certificate for its protocol version, validity dates, full chain and every problem found.
- Trace the route and find the MTU from your local network straight to a site or node server. Paths inside a proxy are not visible.
- When a chosen node is not loaded, the test loads it first, which briefly reconnects the VPN once.

## Fixes

- The core log no longer reports a read error when there are simply no new entries.
