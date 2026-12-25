# Weave Next for Android v0.8.24

## 改进

- Android 12 及以上可在连接守护中选择当前可信 Wi-Fi。开启后，连接到这个接入点时暂停 VPN，流量直连。手动连接后，本次连接在离开该接入点前不再自动暂停。离开后只恢复由此功能暂停的连接。
- 可单独授权 Tasker 等应用连接、断开、切换已有出口和更新订阅。只读授权仍然只允许查看状态。
- 定时断开可选 30 分钟、1 小时、2 小时或自定义时长。在首页和通知中查看倒计时或取消计时。
- 桌面小组件支持小、中两种尺寸，可查看当前出口和网速，点按出口即可进入选择页。
- Weave Share 设置网页增加鸿蒙的手动代理和 PAC 设置步骤。
- 实时连接可按流量、速度、时间或应用排序。在 Android 10 及以上，按应用合并后可查看流量占比，展开连接明细或一次关闭该应用的连接。Android 11 及以上还可借助已有网络记录识别部分较早建立的连接。
- 开启按节点记录后，可查看新记录中能识别节点的流量。流量记录可导出为 CSV。
- 可预览并导出脱敏的内核日志，查看能识别的级别、协议、目标端口、规则类型、去向和错误类别。时间按手机收到日志时的本地时间显示。
- 应用锁支持系统生物识别或锁屏密码，可选择离开应用多久后上锁。锁定期间后台 VPN 继续运行，解锁后回到原页面。
- 可在桌面长按应用图标，直达收藏节点或网络场景。开启应用锁后，先解锁再操作。

## Improvements

- On Android 12 and later, choose the current trusted Wi-Fi access point in Connection guard. When enabled, Weave pauses the VPN there and traffic goes direct. If you connect manually, Weave skips automatic pauses for that session until you leave the access point. When you leave, Weave only resumes connections it paused.
- Authorize individual apps such as Tasker to connect, disconnect, switch to an existing exit or refresh subscriptions. Read-only access still only shares status.
- Schedule a disconnect in 30 minutes, one hour, two hours or a custom interval. Check or cancel the countdown from Home or the notification.
- Small and medium home screen widgets show the current exit and network speed. Tap the exit to open the picker.
- The Weave Share setup page now includes manual proxy and PAC instructions for HarmonyOS.
- Sort live connections by traffic, speed, time or app. On Android 10 and later, group connections by app to see each app’s share of traffic, inspect individual connections or close them together. On Android 11 and later, existing network records can help identify the apps behind some earlier connections.
- Enable per-node recording to see traffic attributable to a node in new records. Export traffic records as CSV.
- Preview and export redacted core logs with the severity, protocol, destination port, rule type, route category and error category when available. Timestamps show the local time when your phone received each entry.
- Protect Weave with system biometrics or your screen lock. Choose how soon to lock after leaving the app. The VPN keeps running in the background. Unlock to return to the page you left.
- Long-press the app icon to reach favorite nodes or network profiles. When the app is locked, unlock it before proceeding.
