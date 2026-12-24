# Weave Next for Android v0.8.10

## 修复

- 修复小屏幕上键盘弹出后，弹窗内容被压得看不见的问题。
- 修复小屏幕上首页大标题盖住连接时长、页面标题和设置卡片文字断行的问题。
- 修复大字体下底部导航的文字顶到选中底色边缘的问题。

## 性能改进

- 连接更快：代理内核提前加载，模拟器实测从启动到连上的时间缩短约 18%。
- 启动更轻：翻译表移到后台准备，首屏少做重复排版，模拟器实测启动时主线程的处理器用时减少约 22%。
- 首页更省电：动画静止时降低刷新频率，背景纹理合并绘制，光晕层数减半；未连接时的处理器占用在模拟器上从约 62% 降到约 5%。
- 安装包小了约 0.4 MB。

## Fixes

- Fixed dialog content being squeezed out of view on small screens when the keyboard opens.
- Fixed the large home headline covering the connection time on small screens, and page titles and settings tiles breaking in the middle of a word.
- Fixed bottom navigation labels touching the edge of the highlight at larger font sizes.

## Performance

- Faster connections: the proxy core now loads ahead of time. On an emulator, the time from launch to connected dropped by about 18%.
- Lighter launch: translations are prepared in the background and the first screen repeats less text layout. On an emulator, main-thread CPU time at launch dropped by about 22%.
- A home screen that uses less power: animations refresh less often at rest, the background texture is drawn in one pass and the glow uses half as many layers. While disconnected, CPU use on an emulator fell from about 62% to about 5%.
- The download is about 0.4 MB smaller.
