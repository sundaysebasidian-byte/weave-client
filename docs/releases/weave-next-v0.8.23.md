# Weave Next for Android v0.8.23

## 改进

- 在服务分流中自建分类，选图标，填入域名和网段，再指定出口。可查看冲突，出口失效时阻断。分类随完整备份保存。
- 点按实时连接或网络记录生成规则，确认应用、地址和出口。可只匹配当前域名，也可覆盖整个主域。
- 在网络场景中给应用或域名临时指定出口，选 15 分钟、1 小时或到今天结束。圆环显示剩余时间，手机重启后临时规则失效。
- 可在连接守护中开启新应用出口提醒。受 Android 后台限制，Weave 在打开时检查。点通知即可为该应用选择出口。
- 本地规则可导出、分享和预览导入。逐条查看冲突，为未知出口重新选路。分享内容不含节点或订阅信息。
- 在规则工具中每行粘贴一个域名，统一选择出口。重复项自动合并，无效行会标出行号。
- 当前规则连续统计满一小时后，可在网络记录中停用检查过但从未命中的本地规则，也可撤销。
- 公共 Wi-Fi 需要认证时，首页提供系统 Wi-Fi 登录入口。允许暂停 VPN 时，可手动确认暂停，登录结束或三分钟后自动尝试重连。暂停期间流量不受 VPN 保护。
- 连接守护用时间线显示每次中断的时长和恢复方式。旧记录缺少时长时显示未知。

## Improvements

- Create service categories with icons, domains, subnets and exits. Review conflicts and block traffic if the chosen exit becomes unavailable. Full backups include these categories.
- Tap a live connection or network record to review the app, destination and exit before saving a rule. Match one host or the entire registrable domain.
- Under Network profiles, route an app or domain for 15 minutes, one hour or until midnight. A ring shows time left. Restarting the phone ends temporary rules.
- Turn on new app reminders in Connection guard. Android limits background alerts, so Weave checks when opened. Tap a notification to choose the app’s exit.
- Export, share and preview local rules. Review conflicts individually and reassign unknown exits. Shared rules omit nodes and subscriptions.
- Paste one domain per line in Rule tools and choose an exit for the list. Weave combines duplicates and marks invalid lines by number.
- After an hour of continuous statistics, disable a checked local rule with no hits from Network records. You can undo the change.
- When public Wi-Fi requires sign-in, Home links to system Wi-Fi settings. Where permitted, confirm a VPN pause to sign in. Weave tries to reconnect after sign-in or three minutes. Traffic is outside the VPN during the pause.
- The Connection guard timeline shows interruption duration and recovery method. Older entries with no duration show an unknown value.
