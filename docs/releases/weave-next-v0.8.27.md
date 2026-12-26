# Weave Next for Android v0.8.27

## 改进

- 重做浅色配色：白色卡片放在浅灰底上，按钮和图标改用墨蓝。绿、琥珀、红只表示正常、留意和失败。深色界面同步调亮卡片，状态颜色更容易分辨。
- 各页改用同一种卡片和间距，区块标题更醒目，数值靠右对齐。设置、网络测量和使用指南的插画跟随新配色。
- 订阅列表直接显示剩余流量，快到期时在名称旁提示天数。详情页用圆环显示剩余，已用、总量和到期分行列出；没有流量信息时用轨道图显示节点。
- 节点列表在延迟线上方显示毫秒数，每个节点都能直接点星标收藏。
- 分流页的三列改为白卡加彩色表头，默认出口显示地区。

## 修复

- 修复浅色下新手引导的状态栏文字看不清的问题。
- 修复从右到左的语言里部分延迟的数字和单位颠倒、诊断页箭头方向相反的问题。
- 修复窄屏配大字号时，较长的“超时”译文挤掉节点名的问题。

## Improvements

- The light theme has been redrawn with white cards on a light gray background and ink blue controls. Green, amber and red now only mean normal, needs attention and failed. Dark cards are slightly brighter, and status colors are easier to tell apart.
- Pages share one card style and spacing, section titles stand out more, and values line up at the end of each row. The drawings in settings, network measurement and the user guide follow the new colors.
- The subscription list shows the data you have left and flags plans that expire soon. The details page shows the remaining data in a ring, with used, total and expiry listed beside it. Plans without data usage show their nodes as an orbit instead.
- The node list shows the latency in milliseconds above each line, and every node can be starred directly.
- The three routing columns are now white cards with colored headers, and the default exit shows its region.

## Fixes

- Fixed status bar text that was hard to read during the quick start in the light theme.
- Fixed reversed numbers and units for some latency readings, and the backwards arrows on the diagnostics page, in right-to-left languages.
- Fixed node names being pushed out by long translations of "timed out" on narrow screens with large text.
