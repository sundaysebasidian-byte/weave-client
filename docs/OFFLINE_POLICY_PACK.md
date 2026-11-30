# Weave 离线策略包

Android 第二阶段支持本地 `weave-policy/v1` JSON。策略包在导入边界校验后，以
Keystore 加密文件保存；启用或停用只会重新编译本地 Mihomo 规则，不会从远端下载规则。

最小格式如下：

```json
{
  "format": "weave-policy/v1",
  "id": "privacy-core",
  "name": "隐私基础",
  "version": 1,
  "description": "本地广告和跟踪器规则",
  "rules": [
    {"type": "domain_suffix", "value": "ads.example.com", "action": "reject"},
    {"type": "process_name", "value": "com.example.browser", "action": "default"}
  ],
  "sha256": "<canonical payload 的 SHA-256 小写十六进制值>"
}
```

`sha256` 覆盖 `format/id/name/version/description/rules` 的确定性 JSON 载荷，不包含
`sha256` 或 `signature` 字段。`signature` 可选，当前只接受 Ed25519：

```json
"signature": {
  "algorithm": "Ed25519",
  "publicKey": "<base64 DER SubjectPublicKeyInfo>",
  "value": "<base64 签名>"
}
```

支持的规则类型为 `domain`、`domain_suffix`、`domain_keyword`、`ip_cidr`、`ip_cidr6`
和 `process_name`；动作是 `default`、`direct`、`reject`。域名、进程名、CIDR、规则数量和
文件大小均有上限，含换行或逗号的值会被拒绝。无签名包仍可由用户明确导入，但界面始终标记为
“无签名·需复核”，不会伪装成受信规则集。


确认导入前可查看本地来源、版本、签名指纹和逐条差异。权限表依「匹配类型 × 动作」对照两个版本的去重声明；数字不代表实际流量。签名有效只说明内容与文件给出的公钥匹配，首次安装签名包需要另外核对发布者公钥指纹。更新须提升版本；已固定的签名钥不能被更新或备份更换，同版备份只能恢复完全相同的内容。

确认导入时，新版始终以停用状态保存。若旧版已启用，预览会提示确认时将替换并停用旧版。启用和停用仍由用户手动控制；停用只移除模块规则，不会恢复到旧版模块。模块不能执行代码、注入 hook 或进行 HTTPS 拦截或解密。
