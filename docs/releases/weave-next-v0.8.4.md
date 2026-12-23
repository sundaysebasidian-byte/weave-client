# Weave Next for Android v0.8.4

## 改进

- 新增「应用联网与限额」，在「设置 → 安全保护」中打开。可让单个应用在熄屏或锁屏时、在后台时，或使用计费网络时禁止联网。
- 「在后台时禁止联网」需要你在系统设置中授予「使用情况访问权限」。没有界面显示在屏幕上就算后台，小组件、悬浮窗和后台播放也算；切换后约 1 秒生效。撤销授权后，这些应用会一直被禁止联网，直到重新授权或关闭此项。
- 可为单个应用设置每日或每月流量限额，用到 80% 和 100% 时各提醒一次，并可选择到限额后禁止联网。
- 联网限制和限额只在 VPN 连接时生效，只管经过 Weave 的流量。DNS 查询、ping 和 Android 下载服务代下的文件无法归到具体应用；共用系统 ID 的应用会一起受限。
- 新增「节点稳定性报告」，在「设置 → 诊断」中打开。根据手动测速历史，对比各节点最近 7 天或 30 天的成功率、延迟和波动。测速历史可保留 31 天。
- 可开启节点异常提醒，默认关闭。它只看应用本来就有的连接，不另发检测，所以没有流量时不会发现问题。
- 新增「按应用抓包」，在「设置 → 诊断」中打开。可设大小和时长上限，文件只留在本机，由你导出为 PCAP。不解密 HTTPS，不含 DNS 查询，重新连接会结束抓包。

## Improvements

- Added App access and limits under Settings → Protection. Block a single app while the screen is off or locked, while it is in the background, or on metered networks.
- Blocking in the background needs usage access, which you grant in Android settings. An app is in the background when none of its screens is visible, which includes widgets, floating windows and background playback; a switch takes about a second to apply. If you withdraw the access, these apps stay blocked until you grant it again or turn the setting off.
- Set a daily or monthly traffic limit for an app, with a reminder at 80% and at 100%, and optionally block it at the limit.
- Access rules and limits work only while the VPN is connected and only for traffic carried by Weave. DNS lookups, ping and files fetched by Android's download service cannot be tied to an app. Apps that share a system ID are limited together.
- Added Node stability report under Settings → Diagnostics. It compares success rate, latency and variation over the last 7 or 30 days, based on your manual speed tests. Test history can now be kept for 31 days.
- Turn on reminders for nodes that keep failing. They are off by default and use only the connections your apps already make, so a problem goes unnoticed while there is no traffic.
- Added Capture app packets under Settings → Diagnostics, with size and time limits. The file stays on your phone until you export it as PCAP. HTTPS is not decrypted, DNS lookups are not included, and reconnecting ends the capture.
