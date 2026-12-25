# Weave Next for Android v0.8.24

## 改进

- Android 12 及以上可在连接守护中选择当前可信 Wi-Fi。开启后，连接到这个接入点时暂停 VPN，流量直连。离开后只恢复由此功能暂停的连接。
- 可单独授权 Tasker 等应用连接、断开、切换已有出口和更新订阅。只读授权仍然只允许查看状态。
- 定时断开可选 30 分钟、1 小时、2 小时或自定义时长。在首页和通知中查看倒计时或取消计时。
- 桌面小组件支持小、中两种尺寸，可查看当前出口和网速，点按出口即可进入选择页。
- Weave Share 设置网页增加鸿蒙的手动代理和 PAC 设置步骤。
- 实时连接可按流量、速度、时间或应用排序。在 Android 10 及以上，按应用合并后可查看流量占比，展开连接明细或一次关闭该应用的连接。
- 开启按节点记录后，可查看新记录中能识别节点的流量。流量记录可导出为 CSV。
- 可预览并导出脱敏的内核日志，保留日志级别和事件类型。
- 应用锁支持系统生物识别或锁屏密码，可选择离开应用多久后上锁。后台 VPN 继续运行。
- 可在桌面长按应用图标，直达收藏节点或网络场景。开启应用锁后，先解锁再操作。

## Improvements

- On Android 12 and later, choose the current trusted Wi-Fi access point in Connection guard. When enabled, Weave pauses the VPN there and traffic goes direct. On leaving, Weave only resumes connections it paused this way.
- Authorize individual apps such as Tasker to connect, disconnect, switch to an existing exit or refresh subscriptions. Read-only access still only shares status.
- Schedule a disconnect in 30 minutes, one hour, two hours or a custom interval. Check or cancel the countdown from Home or the notification.
- Small and medium home screen widgets show the current exit and network speed. Tap the exit to open the picker.
- The Weave Share setup page now includes manual proxy and PAC instructions for HarmonyOS.
- Sort live connections by traffic, speed, time or app. On Android 10 and later, group connections by app to see each app’s share of traffic, inspect individual connections or close them together.
- Enable per-node recording to see traffic attributable to a node in new records. Export traffic records as CSV.
- Preview and export redacted core logs with severity levels and event types.
- Protect Weave with system biometrics or your screen lock. Choose how soon to lock after leaving the app. The VPN keeps running in the background.
- Long-press the app icon to reach favorite nodes or network profiles. When the app is locked, unlock it before proceeding.
