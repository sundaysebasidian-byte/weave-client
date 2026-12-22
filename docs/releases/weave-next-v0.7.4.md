# Weave Next for Android v0.7.4

## 改进

- 首页、分流和设置等页面的卡片、线条与图标统一精修，八种主题色保持不变。
- 流量日历列出当天所有已记录的去向，包括阻止和未知。
- 预览订阅节点时，搜索框固定在顶部，翻到列表深处也能直接改搜索词。

## 修复

- 规则工作坊在不同标签页间切换时，保留各页尚未保存的草稿。
- 保存订阅名称时，保留尚未保存的订阅链接编辑。
- 编辑网络配置时，保存完成不会覆盖随后输入的内容；重连失败后仍可继续编辑并保存。
- 从后台返回连接守护页面时，先重新检查电池权限，不再显示过期状态。
- 切换测速历史的网络类型时，不再短暂显示上一个类型的记录。
- 订阅余量页滚动或旋转屏幕后，保留尚未保存的重置日期。
- 横屏或弹出键盘时，仍可搜索和选择出口。
- 浅色主题下，工具页顶部的状态栏图标恢复清晰可见。
- 英文大字号下，「更新远程订阅」按钮不再被挤压变形。

## 性能改进

- 载入应用分流的固定出口列表时，按订阅直接归组节点，减少查找和中间列表。
- 选择出口时继续输入搜索词，大小写不同也能复用上一次的筛选结果。

## Improvements

- Refined cards, lines and icons across Home, Routes and Settings. The eight theme colors are unchanged.
- The traffic calendar lists every recorded route for the day, including blocked and unknown traffic.
- The search field stays at the top while you browse a subscription's nodes.

## Fixes

- Keep unsaved drafts separate when switching between Rule Workshop tabs.
- Keep unsaved subscription URL edits when saving the subscription name.
- Preserve newer edits when a network profile save finishes, and allow editing and saving again if reconnection fails.
- Recheck battery permissions when returning to Connection Guard instead of showing a stale status.
- Stop briefly showing the previous network type's records when switching the probe history filter.
- Keep an unsaved plan reset day after scrolling or rotating the screen.
- Keep exit search and selection usable in landscape or with the keyboard open.
- Status bar icons on tool pages are readable again in light themes.
- The Update remote subscriptions button no longer collapses with large English text.

## Performance improvements

- Group nodes directly by subscription when loading fixed exits for app routing, reducing lookups and intermediate lists.
- Reuse the previous results while you extend an exit search, even when the letter case differs.
