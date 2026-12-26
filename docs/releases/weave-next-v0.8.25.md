# Weave Next for Android v0.8.25

## 改进

- 实时连接用曲线显示各应用的流量去了哪里。点应用或出口即可筛选，再点取消。点开连接可查看详情、断开连接或生成规则。
- 网络记录按分钟排列请求和 DNS 查询。点柱图可跳到对应时段，时间线显示耗时和失败情况。规则命中次数可用条形图对比。
- 线路对比把各条线路的中位延迟、抖动和失败次数画在同一张图上。点开线路可查看失败率和原因。
- 节点稳定性报告按天显示最近 7 天或 30 天的成功率。格子的高度也能区分稳定程度，没测过的日子留空。

## 修复

- 统一延迟颜色。低于 200 毫秒为良好，200 至 499 毫秒为一般，500 毫秒及以上为差。

## Improvements

- Live connections shows where each app sends traffic. Tap an app or exit to filter and tap again to clear the filter. Open a connection to see details, close it or create a rule.
- Network records groups requests and DNS queries by minute. Tap a bar to jump to that time and check durations and failures on the timeline. Compare rule hit counts with bars.
- Compare median latency, jitter and failed attempts for all routes on one chart. Tap a route to see its failure rate and what went wrong.
- The node stability report shows daily success rates for the last 7 or 30 days. Cell height also indicates stability. Days without tests are blank.

## Fixes

- Latency colors now use the same thresholds throughout the app. Below 200 ms is good, 200–499 ms is fair and 500 ms or more is poor.
