# 构建 Android

## 选择源码版本

复现已发布的 Weave Next 时，先在 [Android 发布页](https://github.com/sundaysebasidian-byte/weave-client/releases/latest)确认版本及标签。请选择与该版本匹配的 `Corresponding-Source.zip`、`Notices.zip` 等附件；GitHub 自动生成的源码 ZIP 不包含完整的对应源码。

在独立工作副本中检出同一标签。以下以 [v0.5.2](https://github.com/sundaysebasidian-byte/weave-client/releases/tag/weave-next-v0.5.2) 为例：

```sh
tag=weave-next-v0.5.2
git fetch origin tag "$tag"
git switch --detach "$tag"
```

`main` 是开发分支，不能代替某次发行的固定源码。旧包名的 Weave 请查阅 [v0.4.0-rc4 记录](releases/v0.4.0-rc4.md)与[迁移指南](ANDROID_PACKAGE_MIGRATION.md)。

## 工具链与构建

安装 JDK 17、Android SDK 37.0（`platforms;android-37.0`）、Build Tools `36.0.0`、NDK `29.0.14206865` 和 CMake `3.31.6`。SDK 命令行工具使用 `15859902` 或更新版本；旧工具不能完整识别新版 SDK 元数据。`compileSdk` 为 37，`targetSdk` 仍为 36，最低版本仍为 26。
在未提交的 `local.properties` 中配置本机 `sdk.dir`，或设置 `ANDROID_HOME`。
Gradle 版本与校验值以仓库 wrapper 为准。

```sh
bash tools/audit-local-release.sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease \
  --no-daemon --no-configuration-cache
```

默认分别构建 ARM64、ARM32、x86、x86_64；不会生成包含四套内核的 universal APK。
只构建现代 ARM64 手机可增加 `-PweaveArm64Only=true`。
无发行签名配置时，`assembleRelease` 输出未签名 APK，不能直接安装。正式发布以 ARM64 为默认；x86_64 独立包仅在对应架构的原生测试、原生产签名及对应源码/许可证检查通过后发布，不能用另一个架构的验收替代。两者同一包名、版本号、构建号，架构不同的 APK 不应互相覆盖。

## 在隔离模拟器上验证

[Android CI](../.github/workflows/android.yml) 使用 Intel Mac 上的独立 x86_64 模拟器，检查加密存储、订阅更新、跨进程读写和启动恢复等场景。系统镜像由工作流按分支选择。Android daily 发版 PR 额外使用 Linux 独立 x86_64 API 37 模拟器，复用同一次 CI 构建保全的普通 APK/测试包与独立 picker 包，不重复 Gradle 构建；任何环境未通过预检均保留失败记录。这些测试不是签名安装包覆盖升级或真实物理设备的验收。

本地复现时，先设置 `ANDROID_HOME`，创建空白、可丢弃的测试模拟器，再构建 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest`。下面的 `emulator-5580` 只是示例，请换成该模拟器的实际序列号：

```sh
WEAVE_ISOLATED_EMULATOR=1 bash tools/test-android-storage.sh emulator-5580
```

使用独立 ADB 服务时同时设置 `WEAVE_TEST_ADB_PORT`。测试会安装应用和测试包；若配置了 `WEAVE_STABLE_DEBUG_APK`，启动对照测试还会卸载该模拟器中的测试应用。不要使用含个人数据的设备或模拟器。

本地测试可使用 `:app:assembleLocalOptimized`：开启 R8 和资源压缩、关闭 debuggable，使用本机开发证书。生产私钥不得进入仓库。覆盖升级要求包名和签名匹配；两者不符时不要卸载或清空数据强行升级。历史版本的证书及验收范围见对应发行记录。

## 内核与许可证

- [内核来源与复现](CORE_PROVENANCE.md)
- [锁定内核与哈希](../core-lock.properties)
- [第三方说明](../THIRD_PARTY.md)
- [发行检查清单](OPEN_SOURCE_RELEASE_CHECKLIST.md)

Android 与 Windows 独立发版。本文仅适用于 Android；其他平台参见[仓库首页](../README.md)。
