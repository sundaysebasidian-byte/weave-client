# Weave Android v0.8.43

## 修复

- 应用内更新会等当前应用管理的 VPN 隧道确实关闭，再调起 Android 安装确认。关闭未确认时不会继续安装。
- 取消或安装失败时，只恢复本次更新暂停的连接。旧安装回调不会重新打开其他连接；手动断开或系统撤销授权优先。

## Fixes

- In-app updates wait for the app-owned VPN tunnel to close before opening Android's installation confirmation. An unconfirmed close does not launch the installer.
- Cancelled or failed installations can resume only the connection paused for that installer session. Explicit disconnects and permission revocations take precedence; callbacks from older installers do not restart a connection.

This release is for Android 8.0 and newer on ARM64. It does not replace the Windows or macOS release.
