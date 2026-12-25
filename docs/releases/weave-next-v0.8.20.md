# Weave Next for Android v0.8.20

## 修复

- 路由器使用 Clash 的 fake-IP 模式时，可以正常导入和更新 HTTPS 域名订阅。
- 开启定时更新后，自动更新会按各订阅建议的间隔执行。没有建议时沿用全局间隔。
- 补齐订阅下载、连接和导入等错误的翻译。新旧未命名订阅的默认名称都会跟随界面语言。
- 旋转屏幕或切换深浅色时，工具页和已填表单保持打开。应用进程被系统回收后，密码、密钥和订阅链接需要重新填写。
- 首页用不同的断线图案区分节点不通和本地没网。点按图案即可换节点或打开系统网络设置。
- 排除系统云备份和换机迁移中的应用数据。仍可使用 Weave 的加密备份迁移配置。

## Fixes

- HTTPS subscriptions with domain names can now be imported and refreshed behind a router running Clash in fake-IP mode.
- Scheduled updates follow each provider’s recommended interval and use the global interval when the provider gives none.
- Download, connection and import errors now have translations. Default names for new and existing unnamed subscriptions follow the interface language.
- Tools and drafts stay open when you rotate the screen or change between light and dark mode. If Android stops the app process, enter passwords, keys and subscription links again.
- The home screen shows different broken lines for an unreachable node and a lost network connection. Tap the line to switch nodes or open network settings.
- App data is excluded from Android cloud backups and device transfers. You can still move your configuration using Weave’s encrypted backups.
