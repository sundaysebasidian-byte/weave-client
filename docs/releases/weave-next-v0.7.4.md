# Weave Next for Android v0.7.4

## 修复

- 规则工作坊在不同标签页间切换时，保留各页尚未保存的草稿。
- 保存订阅名称时，保留尚未保存的订阅链接编辑。
- 编辑网络配置时，保存完成不会覆盖随后输入的内容；重连失败后仍可继续编辑并保存。
- 从后台返回连接守护页面时，先重新检查电池权限，不再显示过期状态。

## 性能改进

- 载入应用分流的固定出口列表时，按订阅直接归组节点，减少查找和中间列表。

## Fixes

- Keep unsaved drafts separate when switching between Rule Workshop tabs.
- Keep unsaved subscription URL edits when saving the subscription name.
- Preserve newer edits when a network profile save finishes, and allow editing and saving again if reconnection fails.
- Recheck battery permissions when returning to Connection Guard instead of showing a stale status.

## Performance improvements

- Group nodes directly by subscription when loading fixed exits for app routing, reducing lookups and intermediate lists.
