# Weave Next for Android v0.8.18

## 改进

- 选择出口时，只有一两个节点的地区合成一张连续的列表，不用反复滑动；没有测过的节点显示一小段虚线。
- 路由方案改为整页，A、B 两套方案并排画成分流图，不同的地方直接标出来，底部一键切换。
- 安全与隐私改为数据流向图，点本机、Weave、节点或遥测即可看到对应说明；完整说明仍可从右上角打开。
- 订阅工具改为底部抽屉。查找相同节点和整理手动节点也移到这里，订阅页顶部更清爽。
- 备份与恢复分成导出、恢复和 WebDAV 三块；恢复中心按时间线显示最近的启动结果。
- 分流方案打开后直接点应用图标，包名清单移到后面。
- 分流页的三列延伸到屏幕底部；路由解释在查询前先画出空的路径。
- 订阅少于五个时不再显示搜索和筛选；快到期的订阅显示剩余天数，已到期的整张变淡。
- 节点连不上时，首页保留线圈，从线圈处断开。

## 修复

- 修复首页还没有测过延迟时，下载和上传旁边空出一格的问题。
- 修复没有安装 Tasker 时仍显示 Tasker 入口的问题。

## Improvements

- In the exit picker, places with only one or two nodes now share one continuous list, so there is less scrolling; nodes that have not been tested show a short dotted line.
- Routing plans now fill a page: plans A and B are drawn side by side, their differences are marked, and one button switches between them.
- Security and privacy is now a drawing of where data goes. Tap this phone, Weave, the node or telemetry to read about it; the full text still opens from the top right.
- Subscription tools now open as a bottom sheet, which also holds identical nodes and manual node management, leaving a cleaner subscriptions page.
- Backup and restore is split into export, restore and WebDAV, and the recovery centre shows recent starts as a timeline.
- App plans open on app icons to tap; the package list has moved further back.
- The three routing columns reach the bottom of the screen, and the route explanation draws its empty path before you ask about one.
- Search and filters are hidden with fewer than five subscriptions. A subscription about to expire shows the days left, and an expired one is faded.
- When a node cannot be reached, the home page keeps its loop and breaks there.

## Fixes

- Fixed an empty gap beside download and upload on the home page before the delay has been measured.
- Fixed the Tasker entry showing when Tasker is not installed.
