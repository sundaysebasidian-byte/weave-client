# Weave Next for Android v0.8.5

## 改进

- 新增「服务分流」，在「设置 → 路由与规则」中打开。可为 AI、即时通讯、流媒体、社交媒体、游戏和开发者网站分别指定出口，查询某个域名属于哪一类，并查看哪些域名会先命中本地规则或其他分类。
- 分类数据随应用提供，点按「更新」才会下载新版，更新后可恢复上一版。选定的出口失效时，这一类会被阻断，不会改走其他线路。
- 新增「配置覆写」，在「高级路由」中打开。用 YAML 添加自己的规则、策略组、节点、Hosts 和 DNS 设置，更新订阅后仍然保留。保存前可预览，不会应用的内容会列出来；VPN 接口、控制接口和监听端口不能改。
- 新增「重复节点」，在「连接进阶 → 策略组范围」中打开。列出多个订阅里参数完全相同的节点，可设为只测试一份。只影响跨订阅的自动选择，已选定的节点不变。
- 可直接导入 OpenVPN 的 `.ovpn` 文件，证书须在文件内；需要账号时会在导入时询问。不支持 TAP、混淆补丁，以及 LZO 以外的压缩。
- 可导入 sing-box 配置里的 Tailscale 节点。OpenVPN、Tailscale 和 MASQUE 节点已通过内核的配置检查，但没有用真实服务器测试过连接。
- 按域名指定 DNS 时，可填写自己的加密 DNS 地址。
- 后台更新订阅失败后，会在约 10、30 和 90 分钟后重试，不再等到下一个更新周期。
- 「实时连接」显示内核占用的内存。

## 修复

- 修复 sing-box 配置里的 SSH 私钥和客户端证书导入后无法使用的问题。已导入的订阅需更新或重新导入一次。

## Improvements

- Added Service routing under Settings → Routing & rules. Choose separate exits for AI, messaging, streaming, social media, games and developer sites, look up which category a domain belongs to, and see which domains are decided first by your local rules or another category.
- The lists ship with the app. A newer version is downloaded only when you tap Update, and you can go back to the previous one. If a chosen exit no longer exists, that category is blocked instead of taking another route.
- Added Configuration override, opened from Advanced routing. Add your own rules, groups, nodes, hosts and DNS settings in YAML; they are kept when a subscription is updated. A preview lists anything that will not be applied. The VPN interface, control API and listening ports cannot be changed.
- Added Duplicate nodes, opened from More connection options → Strategy group scope. It lists nodes with identical parameters in different subscriptions and can test them only once. This affects automatic selection across subscriptions, not nodes you have chosen.
- Import OpenVPN `.ovpn` files directly. Certificates must be inside the file, and Weave asks for the account when one is needed. TAP, obfuscation patches and compression other than LZO are not supported.
- Import Tailscale nodes from sing-box configurations. OpenVPN, Tailscale and MASQUE nodes pass the core's configuration check, but connections have not been tested against real servers.
- Enter your own encrypted DNS address when choosing DNS for a domain.
- When a background subscription update fails, it is retried after about 10, 30 and 90 minutes instead of waiting for the next scheduled update.
- Live connections shows how much memory the core uses.

## Fixes

- Fixed SSH private keys and client certificates from sing-box configurations not working after import. Update or import an existing subscription again to repair it.
