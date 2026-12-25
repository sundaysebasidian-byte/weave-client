# Weave Next for Android v0.8.17

## 改进

- 节点连不上时，首页的曲线会从中间断开，并显示“节点不通”，不再一直显示“已连接”。判断只看应用自己的连接结果，不额外发起检测，VPN 也不会断开。
- 添加订阅、选择节点等表单改为从底部弹出的抽屉，按钮始终在键盘上方。
- 按钮、圆角、字号、搜索框、空页面和加载动画统一成一套样式。
- 选择出口时，收藏星标固定在最右侧，更容易点到。

## 修复

- 修复没有指定出口时，选择页不标出“自动选择”的问题。
- 修复横屏和长文字语言下，设置图标条的名称被截断的问题。
- 修复大字体下，首页“网络与隐私检测”被底部遮住一半的问题。
- 修复未连接时打开内核日志会显示红色错误的问题。

## Improvements

- When a node cannot be reached, the line on the home page breaks in the middle and the status reads “Node unreachable” instead of staying “Connected”. This relies only on your apps' own connections: nothing extra is sent and the VPN stays up.
- Forms such as adding a subscription or choosing a node now rise from the bottom of the screen, with their buttons always above the keyboard.
- Buttons, corners, text sizes, search fields, empty pages and loading animations now share one style.
- In the exit picker, the favourite star stays at the far right and is easier to tap.

## Fixes

- Fixed the exit picker not marking “Automatic” when no exit had been chosen.
- Fixed names being cut off in the settings icon strip in landscape and in languages with longer words.
- Fixed “Network and privacy check” on the home page being half covered at large text sizes.
- Fixed the core log showing a red error when not connected.
