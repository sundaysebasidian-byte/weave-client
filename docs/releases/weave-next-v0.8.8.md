# Weave Next for Android v0.8.8

## 改进

- 新增泄漏检测。它会实际发包，逐项检查流量走向、真实 IP、明文 DNS、解析器、加密 DNS、STUN 和手机上的用户证书，不再只看设置有没有打开。
- 发现问题时，泄漏项排在最前，并显示检测到的地址或证书。
- 没有拿到结果的项目显示「未知」，不会算作安全。
- WebRTC 检测会像网页一样询问 STUN 服务器，能明确回答公网地址有没有暴露。
- 网站检测会显示 ChatGPT 和 Claude 看到的地区，地区不在服务范围内时直接提示。

## 修复

- 修复了节点不支持 UDP 时（HTTP 节点，以及未开启 UDP 的其他节点），UDP 流量会不经代理直接发出、暴露真实 IP 的问题。现在会拦住这部分流量，浏览器等应用会改用 TCP 经代理访问；自己选择直连的流量不受影响。

## Improvements

- New leak test. It sends real traffic to check where connections go, whether your real IP shows, plain DNS, the resolver, encrypted DNS, STUN and user certificates on the phone, instead of only reading the settings.
- Leaks are listed first, with the address or certificate that was found.
- Checks without a result are shown as unknown, never as safe.
- The WebRTC check now asks a STUN server like a web page does, so it can tell whether your public address is exposed.
- Website checks show the region ChatGPT and Claude see, and say when that region is not served.

## Fixes

- Fixed UDP traffic leaving the phone directly, showing the real IP address, when the node does not support UDP (HTTP nodes, and other nodes without UDP turned on). It is now blocked, and apps such as browsers use TCP through the proxy instead. Traffic you route directly on purpose is not affected.
