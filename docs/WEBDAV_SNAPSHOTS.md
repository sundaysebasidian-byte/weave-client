# WebDAV 加密版本

Android 从「设置 → 备份与恢复 → WebDAV」进入。为同一组设备使用单独的 HTTPS 目录，地址以 `/` 结尾。目录要支持 `PROPFIND`、`GET` 和带 `If-None-Match: *` 的 `PUT`。备份密码和 WebDAV 登录密码应当不同。

## Android 同步

- 手动上传每次创建一个新版本。只想临时传输时无需开启定时同步。
- 定时同步默认关闭。开启后，凭据和备份密码在本机用 Android Keystore 加密。系统在非计费网络、电量充足时约每 6 小时调度一次。同步检查其他设备的最新版本，仅在本地备份内容变化时上传。
- 远端版本通过认证解密和备份格式校验后，设备暂存密文。选择「预览已下载的备份」并输入备份密码，再决定是否恢复。同步不会自行改写运行中的路由。
- 选择合并时，只处理应用分流和本地规则。按应用包名或规则类型与匹配值识别冲突。可以选择本机优先或备份优先，现有条目保持原有顺序。新条目追加到末尾。引用的节点和组必须在本机存在。重复选择器、失效引用或预览后发生的配置变化会阻止提交。
- 关闭同步会清除本机保存的同步凭据和暂存版本。服务端文件仍然保留。

## 桌面交换

桌面端可以用 Python 3 运行 [weave_snapshot_sync.py](../tools/weave_snapshot_sync.py)。它只搬运 WVBK 备份密文，不需要备份密码。以下命令以示例地址和目录演示。

```sh
python3 tools/weave_snapshot_sync.py https://dav.example.org/weave/ ./vault --user example
python3 tools/weave_snapshot_sync.py https://dav.example.org/weave/ ./vault --user example --watch
python3 tools/weave_snapshot_sync.py https://dav.example.org/weave/ ./vault --user example --upload ./backup.weavebackup
```

需要登录时在终端提示中输入 WebDAV 密码。默认只下载文件名时间戳最新的版本，已有同名文件会保留。`--watch` 让当前进程每 6 小时检查一次，退出进程后停止。`--upload` 仅上传明确指定的文件一次，同名异内容会报错。请保持设备时钟准确。

工具只检查外层格式。真实性、完整性和配置引用由 Android 在恢复前校验。脚本不会写入 macOS、Windows 或其他客户端的运行配置。
