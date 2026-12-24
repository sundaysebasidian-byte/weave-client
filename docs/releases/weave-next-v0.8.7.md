# Weave Next for Android v0.8.7

## 改进

- 使用 Hysteria2、TUIC 等 QUIC 节点时，节点重启或线路中断后几秒内重建连接，不再等旧会话超时。模拟器上从约 30 秒缩短到 5 秒。
- 自动选择组里的节点接连失联时，切换从约 31 秒缩短到 7 秒（模拟器上测量）。
- 内核反复崩溃后，约 6 秒接回连接。以前第三次崩溃后，系统可能要等半小时以上才重启。
- 隧道还显示已连接、但实际不再传数据时，会自动换一条新隧道。
- 遇到暂时性故障会一直重试，网络变化或亮屏时立即再试，不再几次失败后就停下。
- 其他 VPN 接管连接，或自动连接失败时，会发通知说明原因，点一下即可重新连接。

## 修复

- 修复了连接时在应用内更新 Weave，之后可能一直显示已连接却没有网络的问题。更新前会先收起隧道，装好后自动接回。
- 如果从其他途径覆盖安装时遇到这个问题，Weave 会识别出来并提示重启手机。

## Improvements

- With QUIC-based nodes such as Hysteria2 and TUIC, the connection is rebuilt within seconds after the node restarts or the route breaks, instead of waiting for the old session to time out: about 5 seconds instead of 30 on an emulator.
- When nodes in an automatic group fail one after another, switching takes about 7 seconds instead of 31, measured on an emulator.
- After repeated core crashes the connection returns in about 6 seconds. Before, Android could wait more than half an hour after the third crash.
- A tunnel that still looks connected but no longer carries data is replaced automatically.
- Temporary faults are retried for as long as needed, and at once when the network changes or the screen turns on, instead of stopping after a few attempts.
- A notification explains when another VPN takes over or an automatic connection fails, with one tap to connect again.

## Fixes

- Fixed a problem where updating Weave from within the app while connected could leave it showing Connected with no network. The tunnel now closes before the update and returns afterwards.
- If this happens after installing Weave over itself another way, Weave now detects it and asks you to restart the phone.
