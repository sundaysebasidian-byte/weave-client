# Weave Next for Android v0.8.22

## 改进

- 在固定默认出口的节点详情中选择备用节点。多个站点持续连接失败时，可在首页或 VPN 通知中一键切换。自动切换默认关闭，开启后只切换一次，原节点恢复时不会自动切回。节点详情可查看最近一次切换。
- 点开节点查看协议、传输、加密和 UDP 设置。开启测速历史后，可查看近期延迟和成功率曲线。
- 确认后可显示含凭据的单节点链接和二维码。复制链接会标记为敏感内容。无法完整保留设置的节点不会生成链接。
- 可改显示名或恢复原名。更新订阅后，仍匹配的节点保留显示名，原名和新名都能搜到。单独隐藏的节点可在隐藏列表中恢复，固定引用继续有效。
- 可按名称中的倍率筛选节点，并在订阅设置中限制自动选择的倍率。默认不限，倍率未知的节点仍参与选择。
- 在网络测量中选择多个节点，设置下载总量上限后测速，可随时取消。网络可能计费时会再次确认。
- 在网络测量中对比几个节点访问 Netflix、Facebook 和 Disney+ 入口的响应时间。入口响应不能证明内容可播放。

## Improvements

- Choose a backup in the details of your pinned default node. If connections to several sites keep failing, switch from Home or the VPN notification. Automatic switching is off by default. When enabled, it switches once and does not switch back on recovery. Node details show the last switch.
- View the protocol, transport, encryption and UDP settings. Enable check history to see recent latency and success rates.
- Confirm before revealing a node link and QR code containing credentials. Copied links are marked sensitive. Weave only creates a link if it can preserve all settings.
- Edit or reset a display name. Matching nodes keep their names across refreshes, and search finds both names. Restore individually hidden nodes from the hidden list. Pinned routes still work.
- Filter by multipliers in node names or set a maximum for automatic selection per subscription. The default is unlimited. Unknown multipliers stay eligible.
- Under Network measurements, choose nodes and a total download limit. Cancel at any time. Weave asks again if data charges may apply.
- Compare entry response times for Netflix, Facebook and Disney+ across nodes. A response does not establish that content will play.
