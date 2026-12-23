# Weave Next for Android v0.8.6

## 改进

- 新增「热点直连」，在「设置 → Weave Share」中打开。其他设备连上手机热点就经过 Weave，不用装软件、扫配对码或填代理地址。
- 需要 Android 13 或以上，并在 Shizuku 中授权；已 root 的手机可直接授予 root 权限。没有这两项时，原来的「代理接入」仍可使用。
- 可扫码加入热点，给热点单独指定节点或策略组，限制总速度，查看已连接的设备和用量，并阻止某台设备。选定的出口失效时，热点会被阻断，不会改走其他线路。
- 断开 VPN 时热点一起关闭。Weave 或授权进程意外退出时，热点设备不会改走手机的原始网络。
- 热点设备不能访问手机自身的本地服务。

热点直连已在 Android 模拟器上用第二台模拟设备联网测试过，还没有在各品牌真机上逐一验证。热点设备的下载速度会低于不经过 Weave 的热点。

## Improvements

- Added Hotspot sharing without setup, opened from Settings → Weave Share. Devices that join this phone's hotspot go through Weave, with no app to install, no pairing code and no proxy address to enter.
- Requires Android 13 or later and permission granted through Shizuku. On a rooted phone you can grant root access instead. Without either, sharing through a proxy address still works as before.
- Join by QR code, choose a separate node or group for the hotspot, limit its total speed, see connected devices and data used, and block a device. If the chosen exit no longer exists, the hotspot is blocked instead of taking another route.
- The hotspot turns off when you disconnect the VPN. If Weave or its helper stops unexpectedly, devices on the hotspot do not fall back to the phone's own network.
- Devices on the hotspot cannot reach local services on the phone itself.

This was tested on Android emulators with a second emulated device using the hotspot, not on individual phone brands. Downloads are slower than on a hotspot that does not go through Weave.
