# Weave Android v0.8.37

## 改进

- 新增独立的 x86_64 安装包，ARM64 仍为默认下载。使用 x86_64 的 Android 设备和模拟器可以选择对应版本，无需通用安装包。
- 应用更新按当前已安装的架构选择安装包，拒绝架构不匹配的下载及恢复记录；原有签名、版本和完整性校验保持不变。
- 下载页分别展示 ARM64 和 x86_64 安装包，便于选择适合设备的版本。
- 网络测量首页的七个工具换成和测量结果一致的一笔图形：测速是线结，TLS 是证书环，路由跟踪是跳点。
- 应用锁页面用一把一笔画的锁显示状态，开启后锁梁合上。解锁页也换成同一把锁。
- 线路对比、TLS 和路由跟踪还没填目标时，打开参数面板会直接弹出键盘。

## Improvements

- An independent x86_64 APK is available while ARM64 remains the primary download. Android devices and emulators using x86_64 can install the matching package without a universal APK.
- The updater selects an APK for the installed architecture and rejects mismatched downloads and restored update records. Existing signature, upgrade-version and integrity checks remain unchanged.
- The download page lists ARM64 and x86_64 packages separately, making the matching installer easier to find.
- The seven tools on the network tests page now use the same one-stroke figures as their results: knots for speed, rings for TLS certificates and hops for route tracing.
- App lock shows its status as a padlock drawn in one stroke, and the shackle closes when the lock is on. The unlock screen uses the same padlock.
- When no target is set, opening the settings for line comparison, TLS or route tracing brings up the keyboard right away.
