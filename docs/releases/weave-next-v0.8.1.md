# Weave Next for Android v0.8.1

## 改进

- 新增「网络记录」：开始记录后，已结束和失败的请求也能查到应用、域名、规则、节点和用时。记录只留在内存里，停止记录或断开连接就清除。
- 可查看每次 DNS 查询用了哪个解析服务、耗时和结果，以及连接过该域名的应用。
- 可查看每条规则的命中次数，找出还没有连接命中过的规则。
- 新增「一键排查」：输入域名或选择应用，逐段检查本地网络、DNS、规则、节点和目标网站，指出问题在哪一段。
- 可导出「诊断报告」，内容不含域名、地址、应用、规则内容和节点名称，导出前能预览全文。

## Improvements

- Added Network records. Once you start recording, finished and failed requests show their app, domain, rule, node and duration. Records stay in memory and are cleared when you stop or disconnect.
- See which resolver answered each DNS query, how long it took and the result, along with the apps that connected to that domain.
- See how many times each rule was matched and find rules no connection has reached.
- Added Find the problem. Enter a domain or choose an app to check the local network, DNS, rules, node and destination step by step and see where the connection fails.
- Export a diagnostic report that leaves out domains, addresses, apps, rule contents and node names. You can preview the full text first.
