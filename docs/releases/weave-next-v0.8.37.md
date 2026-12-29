# Weave Android v0.8.37

## 改进

- 新增独立的 x86_64 安装包，ARM64 仍为默认下载。使用 x86_64 的 Android 设备和模拟器可以选择对应版本，无需通用安装包。
- 应用更新按当前已安装的架构选择安装包，拒绝架构不匹配的下载及恢复记录；原有签名、版本和完整性校验保持不变。
- 下载页分别展示 ARM64 和 x86_64 安装包，便于选择适合设备的版本。

## Improvements

- An independent x86_64 APK is available while ARM64 remains the primary download. Android devices and emulators using x86_64 can install the matching package without a universal APK.
- The updater selects an APK for the installed architecture and rejects mismatched downloads and restored update records. Existing signature, upgrade-version and integrity checks remain unchanged.
- The download page lists ARM64 and x86_64 packages separately, making the matching installer easier to find.
