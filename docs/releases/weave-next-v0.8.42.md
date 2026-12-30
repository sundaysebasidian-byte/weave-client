# Weave Android v0.8.42

## 改进

- 设置 → 帮助新增更新主页入口，可查看官方更新记录与下载；原应用更新功能保持不变。
- 支持设置搜索、11 种内置语言以及无法打开网页时的提示。搜索键不会自行跳出应用。

## Improvements

- Settings → Help now links to the official update website. In-app update checking remains unchanged.
- The entry is searchable and available in all 11 built-in languages. It reports when no app can open the link; the search key never launches the external website.

## Release verification

Android release candidates continue to require the original complete ARM64 managed acceptance and signed upgrade checks. For an exactly matching accepted daily PR, the main-branch workflow verifies the already completed result instead of repeating the same build and device suite. Other contributors retain the existing check path.
