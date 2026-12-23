# 内核升级与订阅格式维护（Android）

订阅导入只有一条路径：**识别格式 → 逐条转换 → 按内核的写法输出 → 加密保存**。远程订阅、文件、粘贴、二维码、局域网互传、节点集合都走这一条。

## 代码在哪里

| 职责 | 文件（`app/src/main/java/io/weave/client/`） |
|---|---|
| 对外入口 | `subscription/SubscriptionImport.kt`、`SubscriptionPreparation.kt` |
| 格式清单与 Base64 拆包 | `subscription/convert/NodeDocuments.kt` 的 `FORMATS` |
| 分享链接协议清单 | `subscription/convert/ShareLinkReader.kt` 的 `CONVERTERS` |
| 各 JSON、配置格式 | `convert/SingBoxReader.kt`、`XrayReader.kt`、`OpenVpnReader.kt`、`OtherReaders.kt` |
| **内核接受什么**（协议名、字段拼写、传输方式） | `convert/CoreProtocol.kt`，只有这里写内核专有的拼法 |
| TLS、传输层、XHTTP | `convert/TlsSettings.kt`、`Transport.kt`、`XhttpOptions.kt` |
| 节点集合的筛选和覆盖 | `convert/ProviderRules.kt` |
| 跳过节点的原因 | `convert/SkippedNode.kt` |
| 连接时隔离内核拒绝的节点 | `core/engine/CoreNodeScreen.kt` |

## 支持范围

内核版本以 [`core-lock.properties`](../core-lock.properties) 的 `mihomo.version` 为准，当前 v1.19.35。

| 协议 | 分享链接 | sing-box | Xray / V2Ray | Clash YAML |
|---|---|---|---|---|
| Shadowsocks（含 2022 与 obfs、v2ray-plugin、shadow-tls 等插件） | ✓ | ✓ | ✓ | ✓ |
| ShadowsocksR | ✓ | ✓ | | ✓ |
| VMess、VLESS（含 REALITY、Vision、XHTTP） | ✓ | ✓ | ✓ | ✓ |
| Trojan | ✓ | ✓ | ✓ | ✓ |
| Hysteria 2 | ✓ | ✓ | ✓ | ✓ |
| Hysteria、TUIC、AnyTLS、SSH | ✓ | ✓ | | ✓ |
| WireGuard（另支持 `.conf`，含 AmneziaWG） | ✓ | ✓ | ✓ | ✓ |
| SOCKS5、HTTP(S) | ✓ | ✓ | ✓ | ✓ |
| Snell、Mieru | ✓ | | | ✓ |
| OpenVPN（`.ovpn` 文件，证书须内嵌） | | | | ✓ |
| Tailscale | | ✓ | | ✓ |
| MASQUE 等随包内核支持的其他类型 | | | | ✓ |

另外支持 SIP008（Shadowsocks JSON）、上述内容的 Base64 包装，以及 `proxy-providers` 的筛选、改名、覆盖和自定义请求头。

目前不支持，遇到时会跳过并说明原因：

- **QUIC 传输、SOCKS4、sing-box 自定义 CA 证书、AnyTLS 加 REALITY**：当前内核没有对应能力，勉强导入会连不上或悄悄降级。
- **EasyTier、ZeroTier**：随包内核构建时去掉了这两个出站，内核会拒绝这类节点，连接时单独排除。原因见 [`CORE_PROVENANCE.md`](CORE_PROVENANCE.md)。
- **节点集合的 `override-expr` 和 `file` 类型**：前者是内核内部的表达式语言，后者指向别的设备上的文件。

OpenVPN、Tailscale 和 MASQUE 只验证到内核接受转换后的配置，没有账号做过真实连接。补充说明：

- **OpenVPN**：由 `OpenVpnReader` 转换。引用外部证书文件、TAP、压缩（LZO 除外）、代理和混淆补丁会拒绝并写明选项。缺用户名和密码时在导入时询问，随订阅加密保存。内核只用 CA 验证服务器，不检查 `verify-x509-name` 和 `remote-cert-tls`。
- **Tailscale**：每个节点使用独立的状态目录，删除订阅时一并删除。

Surge、Loon、Quantumult X 的配置文件不能识别。订阅地址只接受 HTTPS，且不接受写在地址里的用户名和密码。

## 容错规则

- 一条节点有问题只跳过这一条。能用的照常导入，跳过的数量、名称和原因显示给用户。
- 一条能用的都没有时，导入失败并给出第一条的具体原因，旧数据不变。
- 不确定的字段不能猜。会影响能否连接的选项（加密、传输、REALITY）认不出时跳过该节点，不会去掉选项后继续导入。
- 错误信息和日志不写原始行，里面可能有密码。
- 同名节点从第二个起加编号，因为内核按名称查找，会丢掉后面的同名节点。已保存的分流和分组引用保持不变。
- 导入时没发现、内核仍然拒绝的节点，在连接时被单独找出来排除，其余节点照常连接。指向它的分流会被阻断，不会改走别的线路。

## 新增协议或格式

1. **协议**：在 `CoreProtocol` 加一行，在 `ShareLinkReader.CONVERTERS` 登记链接前缀并写转换函数；JSON 格式需要时，在对应读取器的类型表里加一行。
2. **格式**：写一个读取器，返回 `ConvertedNodes`，在 `NodeDocuments.FORMATS` 加一行。
3. 在 `app/src/test/.../subscription/convert/SubscriptionCorpus.kt` 加样本：输入原文和期望字段。样本只用 `example` 域名和编造的密钥。
4. 运行 `./gradlew testDebugUnitTest`。`CoreSchemaTest` 会指出内核不认识的字段，`CorpusConversionTest` 会核对取值，并写出 `app/build/core-compat/nodes.yaml`。
5. 让内核自己判断：

   ```bash
   cd tools/core-compat
   go run -tags foss,with_gvisor,cmfa,no_easytier,no_zerotier . check ../../app/build/core-compat/nodes.yaml
   ```

CI 每次都会执行第 4、5 步。

## 升级内核

先看影响，不改仓库：

```bash
cp -r tools/core-compat /tmp/next-core && cd /tmp/next-core
go get github.com/metacubex/mihomo@v1.19.XX && go mod tidy
go run -tags foss,with_gvisor,cmfa,no_easytier,no_zerotier . schema | diff "$OLDPWD/app/src/test/resources/core-schema.json" -
go run -tags foss,with_gvisor,cmfa,no_easytier,no_zerotier . check "$OLDPWD/app/build/core-compat/nodes.yaml"
```

差异里被删除或改名的字段需要处理，新增的协议和字段可以以后再接。

确认后按顺序做：

1. 按 [`CORE_PROVENANCE.md`](CORE_PROVENANCE.md) 审计源码，重新应用补丁，构建四个 ABI。
2. 更新 `core-lock.properties` 的提交、`mihomo.version`、`cmfa.version` 和各项 SHA-256。应用内显示的内核版本、运行中内核报告的提交号和请求订阅时的客户端标识都从这里读取，不用另改。
3. 在 `tools/core-compat` 执行 `go get github.com/metacubex/mihomo@<版本> && go mod tidy`，再用 `schema` 的输出覆盖 `app/src/test/resources/core-schema.json`。
   依赖审查若指出上游固定的旧依赖有漏洞，在这里用 `go get <模块>@latest` 升级它；这只影响检查工具，不影响随包内核。
4. 运行单元测试。版本不一致、字段消失、内核新增了可用的传输方式，都会在 `CoreSchemaTest` 里失败并写明位置，按提示改 `CoreProtocol`。
5. `CoreNodeScreen` 依赖内核的报错格式（`proxy N error`、`unsupport proxy type`）来定位节点。上游改了措辞仍能工作，只是要多试几次；顺手更新可以保持速度。
