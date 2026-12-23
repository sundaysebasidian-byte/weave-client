package io.weave.client.subscription.convert

import io.weave.client.subscription.SubscriptionFormat
import java.util.Base64

/**
 * One example for every way of writing a node that Weave claims to understand, with invented
 * servers and keys. [CorpusConversionTest] checks the converted fields, and `tools/core-compat`
 * passes the same nodes to the pinned core's own parser. Add a case here for every new format,
 * protocol or option.
 */
internal object SubscriptionCorpus {
    const val UUID = "00000000-0000-4000-8000-000000000001"
    /** 32 bytes of 0x11 and 0x22: valid as keys, obviously not anyone's. */
    const val KEY = "ERERERERERERERERERERERERERERERERERERERERERE="
    const val PEER_KEY = "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI="
    const val REALITY_KEY = "ERERERERERERERERERERERERERERERERERERERERERE"
    /** A SEC 1 private key made of 0x11 bytes, and the public half of an unrelated discarded key. */
    val EC_KEY: String = Base64.getEncoder().encodeToString(byteArrayOf(0x30, 0x31, 2, 1, 1, 4, 0x20) + ByteArray(32) { 0x11 } +
        byteArrayOf(0xa0.toByte(), 0x0a, 6, 8, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 3, 1, 7))
    const val EC_PEER_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAdw6mEt9DKKQY5oBIaek0mneNJf6Cn54YbBpex++01n1wmXmy1+rVnJUyADTuhOfvyY28rop5qAcAo9tJZ3h3g=="
    val PIN = "ab".repeat(32)

    fun base64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())
    fun base64Url(text: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
    fun vmess(json: String) = "vmess://" + base64(json)

    /** [fields] uses dots for nested keys and must all be present in the only converted node. */
    class Case(val title: String, val format: SubscriptionFormat, val input: String, vararg val fields: Pair<String, Any?>)

    private fun link(title: String, input: String, vararg fields: Pair<String, Any?>) =
        Case(title, SubscriptionFormat.URI_LIST, input, *fields)
    private fun singBox(title: String, outbound: String, vararg fields: Pair<String, Any?>) =
        Case(title, SubscriptionFormat.SING_BOX_JSON, """{"outbounds":[$outbound,{"type":"direct","tag":"direct"}]}""", *fields)
    private fun xray(title: String, outbound: String, vararg fields: Pair<String, Any?>) =
        Case(title, SubscriptionFormat.V2RAY_JSON, """{"outbounds":[$outbound,{"protocol":"freedom","tag":"direct"}]}""", *fields)

    private const val XRAY_USER = """"settings":{"vnext":[{"address":"edge.example","port":443,"users":[{"id":"$UUID","encryption":"none"}]}]}"""
    private const val SING_VLESS = """"type":"vless","tag":"n","server":"edge.example","server_port":443,"uuid":"$UUID""""

    val links = listOf(
        link("ss SIP002", "ss://${base64Url("aes-256-gcm:p:w/1")}@edge.example:8388#Node%20A",
            "name" to "Node A", "type" to "ss", "cipher" to "aes-256-gcm", "password" to "p:w/1", "port" to 8388, "udp" to true),
        link("ss SIP002 plain user info", "ss://2022-blake3-aes-256-gcm:${KEY.replace("=", "%3D")}@edge.example:8388#n",
            "cipher" to "2022-blake3-aes-256-gcm", "password" to KEY),
        link("ss before SIP002", "ss://${base64("chacha20-ietf-poly1305:p@ss@edge.example:8388")}#old", "password" to "p@ss", "server" to "edge.example"),
        link("ss cipher alias", "ss://${base64("CHACHA20-POLY1305:pw")}@edge.example:8388#n", "cipher" to "chacha20-ietf-poly1305"),
        link("ss without encryption", "ss://${base64("none:")}@edge.example:8388#n", "cipher" to "none"),
        link("ss simple-obfs", "ss://${base64Url("aes-128-gcm:pw")}@edge.example:8388/?plugin=obfs-local%3Bobfs%3Dtls%3Bobfs-host%3Dwww.example.com#n",
            "plugin" to "obfs", "plugin-opts.mode" to "tls", "plugin-opts.host" to "www.example.com"),
        link("ss v2ray-plugin", "ss://${base64Url("aes-128-gcm:pw")}@edge.example:443/?plugin=v2ray-plugin%3Btls%3Bhost%3Dcdn.example%3Bpath%3D%2Fa%5C%3Db%3Bmux%3D0#n",
            "plugin" to "v2ray-plugin", "plugin-opts.mode" to "websocket", "plugin-opts.tls" to true, "plugin-opts.path" to "/a=b", "plugin-opts.mux" to false),
        link("ss shadow-tls plugin", "ss://${base64Url("aes-128-gcm:pw")}@edge.example:443?plugin=shadow-tls%3Bhost%3Dwww.example.com%3Bpassword%3Dtls-pw%3Bversion%3D3#n",
            "plugin" to "shadow-tls", "plugin-opts.version" to 3, "plugin-opts.password" to "tls-pw", "client-fingerprint" to "chrome"),
        link("ss Shadowrocket shadow-tls", "ss://${base64Url("aes-128-gcm:pw")}@edge.example:443?shadow-tls=${base64("""{"version":"3","host":"www.example.com","password":"tls-pw"}""")}#n",
            "plugin" to "shadow-tls", "plugin-opts.host" to "www.example.com"),
        link("ss UDP over TCP", "ss://${base64Url("aes-128-gcm:pw")}@edge.example:443?uot=1#n", "udp-over-tcp" to true),
        link("ssr", "ssr://" + base64Url("edge.example:443:auth_aes128_md5:chacha20-ietf:tls1.2_ticket_auth:${base64Url("pw")}/?obfsparam=${base64Url("www.example.com")}&protoparam=${base64Url("1:a")}&remarks=${base64Url("节点")}"),
            "name" to "节点", "protocol" to "auth_aes128_md5", "obfs" to "tls1.2_ticket_auth", "obfs-param" to "www.example.com", "protocol-param" to "1:a"),
        link("ssr IPv6", "ssr://" + base64Url("2001:db8::1:443:origin:aes-256-cfb:plain:${base64Url("pw")}"), "server" to "2001:db8::1", "port" to 443),
        link("vmess tcp", vmess("""{"v":"2","ps":"n","add":"edge.example","port":"443","id":"$UUID","aid":"0","net":"tcp","type":"none"}"""),
            "uuid" to UUID, "alterId" to 0, "cipher" to "auto", "network" to null, "tls" to null),
        link("vmess ws tls", vmess("""{"ps":"n","add":"edge.example","port":443,"id":"$UUID","aid":0,"scy":"none","net":"ws","host":"cdn.example","path":"/ws?ed=2048","tls":"tls","sni":"sni.example","alpn":"h2,http/1.1","fp":"firefox"}"""),
            "network" to "ws", "ws-opts.path" to "/ws?ed=2048", "ws-opts.headers.Host" to "cdn.example", "tls" to true, "servername" to "sni.example",
            "alpn" to listOf("h2", "http/1.1"), "client-fingerprint" to "firefox", "cipher" to "none"),
        link("vmess http disguise", vmess("""{"ps":"n","add":"edge.example","port":80,"id":"$UUID","net":"tcp","type":"http","host":"a.example,b.example","path":"/x"}"""),
            "network" to "http", "http-opts.path" to listOf("/x"), "http-opts.headers.Host" to listOf("a.example", "b.example")),
        link("vmess h2", vmess("""{"ps":"n","add":"edge.example","port":443,"id":"$UUID","net":"h2","path":"/x","tls":"tls","sni":"sni.example"}"""),
            "network" to "h2", "h2-opts.host" to listOf("sni.example"), "h2-opts.path" to "/x"),
        link("vmess grpc", vmess("""{"ps":"n","add":"edge.example","port":443,"id":"$UUID","net":"grpc","path":"svc","type":"gun","tls":"tls"}"""), "grpc-opts.grpc-service-name" to "svc"),
        link("vmess httpupgrade", vmess("""{"ps":"n","add":"edge.example","port":443,"id":"$UUID","net":"httpupgrade","host":"cdn.example","path":"/up","tls":"tls"}"""),
            "network" to "ws", "ws-opts.v2ray-http-upgrade" to true, "ws-opts.headers.Host" to "cdn.example"),
        link("vmess kcp", vmess("""{"ps":"n","add":"edge.example","port":443,"id":"$UUID","net":"kcp","type":"wechat-video","path":"seed"}"""),
            "network" to "kcp", "mkcp-opts.seed" to "seed", "mkcp-opts.header" to "wechat-video"),
        link("vmess standard link", "vmess://$UUID@edge.example:443?encryption=aes-128-gcm&security=tls&type=ws&path=%2Fws&host=cdn.example&packetEncoding=xudp#n",
            "cipher" to "aes-128-gcm", "tls" to true, "network" to "ws", "packet-encoding" to "xudp"),
        link("vmess Shadowrocket", "vmess://${base64Url("auto:$UUID@edge.example:443")}?remarks=Rocket&obfs=websocket&obfsParam=cdn.example&path=/ws&tls=1&peer=sni.example&alterId=0",
            "name" to "Rocket", "ws-opts.headers.Host" to "cdn.example", "servername" to "sni.example"),
        link("vmess old standard link", "vmess://ws+tls:$UUID-0@edge.example:443/?path=/ws&host=cdn.example&tlsServerName=sni.example#n",
            "uuid" to UUID, "network" to "ws", "tls" to true, "servername" to "sni.example"),
        link("vless reality vision", "vless://$UUID@edge.example:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.example.com&fp=chrome&pbk=$REALITY_KEY&sid=0123abcd&type=tcp&headerType=none#n",
            "flow" to "xtls-rprx-vision", "tls" to true, "reality-opts.public-key" to REALITY_KEY, "reality-opts.short-id" to "0123abcd", "encryption" to null, "network" to null),
        link("vless short id that looks like a number", "vless://$UUID@edge.example:443?security=reality&pbk=$REALITY_KEY&sid=0e12#n", "reality-opts.short-id" to "0e12"),
        link("vless ws host from sni", "vless://$UUID@192.0.2.1:443?security=tls&sni=sni.example&type=ws&path=/ws#n", "ws-opts.headers.Host" to "sni.example"),
        link("vless ws early data", "vless://$UUID@edge.example:443?security=tls&type=ws&host=cdn.example&path=/ws&ed=2560#n",
            "ws-opts.max-early-data" to 2560, "ws-opts.early-data-header-name" to "Sec-WebSocket-Protocol"),
        link("vless httpupgrade", "vless://$UUID@edge.example:443?security=tls&type=httpupgrade&host=cdn.example&path=/up#n",
            "network" to "ws", "ws-opts.v2ray-http-upgrade" to true, "ws-opts.path" to "/up"),
        link("vless xhttp", "vless://$UUID@edge.example:443?security=tls&type=xhttp&host=cdn.example&path=/x&mode=packet-up&extra=%7B%22xPaddingBytes%22%3A%22100-1000%22%2C%22noGRPCHeader%22%3Atrue%2C%22scMaxEachPostBytes%22%3A1000000%2C%22xmux%22%3A%7B%22maxConcurrency%22%3A%2216-32%22%7D%7D#n",
            "network" to "xhttp", "xhttp-opts.mode" to "packet-up", "xhttp-opts.x-padding-bytes" to "100-1000", "xhttp-opts.no-grpc-header" to true,
            "xhttp-opts.sc-max-each-post-bytes" to "1000000", "xhttp-opts.reuse-settings.max-concurrency" to "16-32"),
        link("vless splithttp with a separate download", "vless://$UUID@edge.example:443?security=reality&pbk=$REALITY_KEY&type=splithttp&path=/x&mode=stream-up&extra=" +
            percent("""{"downloadSettings":{"address":"down.example","port":443,"security":"tls","tlsSettings":{"serverName":"down.example","alpn":["h2"]},"xhttpSettings":{"path":"/x"}}}""") + "#n",
            "xhttp-opts.download-settings.server" to "down.example", "xhttp-opts.download-settings.servername" to "down.example"),
        link("vless h2", "vless://$UUID@edge.example:443?security=tls&type=http&host=a.example&path=/h#n", "network" to "h2", "h2-opts.host" to listOf("a.example")),
        link("vless tcp http disguise", "vless://$UUID@edge.example:80?type=tcp&headerType=http&host=a.example&path=/h#n", "network" to "http"),
        link("vless grpc", "vless://$UUID@edge.example:443?security=tls&type=grpc&serviceName=svc&mode=gun#n", "grpc-opts.grpc-service-name" to "svc"),
        link("vless pinned certificate and ECH", "vless://$UUID@edge.example:443?security=tls&pcs=$PIN&ech=AAAA&alpn=h3%2Ch2#n",
            "fingerprint" to PIN, "ech-opts.enable" to true, "ech-opts.config" to "AAAA", "alpn" to listOf("h3", "h2")),
        link("vless with HTML entities", "vless://$UUID@edge.example:443?security=tls&amp;type=ws&amp;path=/ws#n", "network" to "ws"),
        link("vless underscore host and raw spaces", "vless://$UUID@my_edge.example:443?security=tls#香港 {01} | A", "server" to "my_edge.example", "name" to "香港 {01} | A"),
        link("trojan", "trojan://p%40w@edge.example:443?sni=sni.example&allowInsecure=1&type=ws&host=cdn.example&path=/ws#n",
            "password" to "p@w", "sni" to "sni.example", "skip-cert-verify" to true, "network" to "ws", "tls" to null),
        link("trojan with peer and legacy ws", "trojan://pw@edge.example:443?peer=sni.example&ws=1&wspath=/ws#n", "sni" to "sni.example", "ws-opts.path" to "/ws"),
        link("trojan grpc reality", "trojan://pw@edge.example:443?security=reality&pbk=$REALITY_KEY&sid=&sni=www.example.com&type=grpc&serviceName=svc#n",
            "reality-opts.public-key" to REALITY_KEY, "client-fingerprint" to "chrome", "grpc-opts.grpc-service-name" to "svc"),
        link("trojan-go", "trojan-go://pw@edge.example:443?type=ws&host=cdn.example&path=/ws&encryption=ss;aes-128-gcm;inner#n",
            "type" to "trojan", "ss-opts.enabled" to true, "ss-opts.password" to "inner"),
        link("anytls", "anytls://pw@edge.example?sni=sni.example&insecure=0&hpkp=$PIN#n", "port" to 443, "sni" to "sni.example", "fingerprint" to PIN),
        link("hysteria", "hysteria://edge.example:36712?protocol=udp&auth=secret&peer=sni.example&insecure=1&upmbps=100&downmbps=200&alpn=hysteria&obfs=xplus&obfsParam=mask#n",
            "auth-str" to "secret", "up" to "100", "down" to "200", "obfs" to "mask", "sni" to "sni.example", "alpn" to listOf("hysteria")),
        link("hysteria without bandwidth", "hysteria://edge.example:36712?auth=secret#n", "up" to "10", "down" to "50"),
        link("hysteria2", "hysteria2://us%3Aer:pw@edge.example:443/?insecure=1&obfs=salamander&obfs-password=mask&pinSHA256=${PIN.chunked(2).joinToString("%3A")}&sni=sni.example&up=30&down=200#n",
            "password" to "us:er:pw", "obfs" to "salamander", "obfs-password" to "mask", "fingerprint" to PIN, "up" to "30"),
        link("hysteria2 port hopping", "hy2://pw@edge.example:443,20000-30000?sni=sni.example#n", "port" to 443, "ports" to "443,20000-30000"),
        link("hysteria2 separate ports", "hy2://pw@edge.example?mport=20000-30000&hop-interval=30#n", "port" to 443, "ports" to "20000-30000", "hop-interval" to "30"),
        link("tuic v5", "tuic://$UUID:pw@edge.example:443?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=sni.example&allow_insecure=1&disable_sni=0#n",
            "uuid" to UUID, "congestion-controller" to "bbr", "alpn" to listOf("h3"), "udp-relay-mode" to "native", "disable-sni" to null),
        link("tuic v4", "tuic://token@edge.example:443?version=4&alpn=h3#n", "token" to "token", "uuid" to null),
        link("wireguard", "wireguard://${percent(KEY)}@edge.example:51820?publickey=${percent(PEER_KEY)}&address=172.16.0.2%2F32%2C2001%3Adb8%3A%3A2%2F128&reserved=1%2C2%2C3&mtu=1280&presharedkey=${percent(KEY)}#n",
            "private-key" to KEY, "public-key" to PEER_KEY, "ip" to "172.16.0.2/32", "ipv6" to "2001:db8::2/128", "reserved" to listOf(1, 2, 3), "mtu" to 1280, "udp" to true),
        link("socks", "socks://${base64("user:pw")}@edge.example:1080#n", "type" to "socks5", "username" to "user", "password" to "pw"),
        link("socks5h without login", "socks5h://edge.example:1080#n", "type" to "socks5", "username" to null),
        link("http", "http://user:pw@edge.example:8080#n", "type" to "http", "tls" to null),
        link("http over tls", "http://user:pw@edge.example:443?tls=1&sni=sni.example#n", "tls" to true, "sni" to "sni.example"),
        link("snell", "snell://pw@edge.example:443?version=3&obfs=http&obfs-host=www.example.com#n", "psk" to "pw", "version" to 3, "udp" to true, "obfs-opts.mode" to "http"),
        link("snell version 2", "snell://pw@edge.example:443?version=2#n", "udp" to null),
        link("mieru", "mierus://user:pw@edge.example?port=2000-2100&protocol=TCP&multiplexing=MULTIPLEXING_LOW&profile=p#n", "port-range" to "2000-2100", "port" to null, "transport" to "TCP"),
        link("ssh", "ssh://root:pw@edge.example#n", "port" to 22, "username" to "root", "password" to "pw"),
        link("international host name", "trojan://pw@例子.example:443#n", "server" to "xn--fsqu00a.example"),
    )

    val singBox = listOf(
        singBox("sing-box vless reality", """{$SING_VLESS,"flow":"xtls-rprx-vision","packet_encoding":"xudp","tls":{"enabled":true,"server_name":"www.example.com","utls":{"enabled":true,"fingerprint":"chrome"},"reality":{"enabled":true,"public_key":"$REALITY_KEY","short_id":"ab"}}}""",
            "flow" to "xtls-rprx-vision", "servername" to "www.example.com", "reality-opts.short-id" to "ab", "packet-encoding" to "xudp"),
        singBox("sing-box ws early data", """{$SING_VLESS,"tls":{"enabled":true,"alpn":"http/1.1"},"transport":{"type":"ws","path":"/ws","headers":{"Host":["cdn.example"]},"max_early_data":2048,"early_data_header_name":"Sec-WebSocket-Protocol"}}""",
            "ws-opts.headers.Host" to "cdn.example", "ws-opts.max-early-data" to 2048, "alpn" to listOf("http/1.1")),
        singBox("sing-box httpupgrade", """{$SING_VLESS,"tls":{"enabled":true},"transport":{"type":"httpupgrade","path":"/up","host":"cdn.example"}}""", "ws-opts.v2ray-http-upgrade" to true, "ws-opts.headers.Host" to "cdn.example"),
        singBox("sing-box http over tls", """{$SING_VLESS,"tls":{"enabled":true},"transport":{"type":"http","host":["cdn.example"],"path":"/h"}}""", "network" to "h2"),
        singBox("sing-box grpc and multiplex", """{$SING_VLESS,"tls":{"enabled":true},"transport":{"type":"grpc","service_name":"svc"},"multiplex":{"enabled":true,"protocol":"smux","max_streams":8,"brutal":{"enabled":true,"up_mbps":50,"down_mbps":100}}}""",
            "grpc-opts.grpc-service-name" to "svc", "smux.protocol" to "smux", "smux.max-streams" to 8, "smux.brutal-opts.up" to "50"),
        singBox("sing-box vmess", """{"type":"vmess","tag":"n","server":"edge.example","server_port":443,"uuid":"$UUID","security":"auto","alter_id":0,"global_padding":true,"authenticated_length":true}""", "global-padding" to true),
        singBox("sing-box trojan", """{"type":"trojan","tag":"n","server":"edge.example","server_port":443,"password":"pw","tls":{"enabled":true,"insecure":true}}""", "skip-cert-verify" to true, "tls" to null),
        singBox("sing-box anytls", """{"type":"anytls","tag":"n","server":"edge.example","server_port":443,"password":"pw","tls":{"enabled":true,"server_name":"sni.example","ech":{"enabled":true,"config":["-----BEGIN ECH CONFIGS-----","AAAA","-----END ECH CONFIGS-----"]}}}""",
            "type" to "anytls", "sni" to "sni.example", "ech-opts.config" to "AAAA"),
        singBox("sing-box hysteria", """{"type":"hysteria","tag":"n","server":"edge.example","server_port":443,"up_mbps":50,"down_mbps":100,"obfs":"mask","auth_str":"secret","tls":{"enabled":true,"alpn":["hysteria"]}}""", "up" to "50", "auth-str" to "secret"),
        singBox("sing-box hysteria2 hopping", """{"type":"hysteria2","tag":"n","server":"edge.example","server_ports":["20000:30000"],"hop_interval":"30s","up_mbps":50,"down_mbps":100,"password":"pw","obfs":{"type":"salamander","password":"mask"},"tls":{"enabled":true}}""",
            "ports" to "20000-30000", "port" to 20000, "hop-interval" to 30, "obfs-password" to "mask"),
        singBox("sing-box tuic", """{"type":"tuic","tag":"n","server":"edge.example","server_port":443,"uuid":"$UUID","password":"pw","congestion_control":"cubic","zero_rtt_handshake":true,"tls":{"enabled":true,"alpn":["h3"]}}""", "reduce-rtt" to true),
        singBox("sing-box shadowsocks with plugin", """{"type":"shadowsocks","tag":"n","server":"edge.example","server_port":443,"method":"aes-128-gcm","password":"pw","plugin":"obfs-local","plugin_opts":"obfs=http;obfs-host=www.example.com","udp_over_tcp":{"enabled":true,"version":2}}""",
            "plugin" to "obfs", "plugin-opts.mode" to "http", "udp-over-tcp-version" to 2),
        singBox("sing-box shadowtls", """{"type":"shadowsocks","tag":"n","method":"2022-blake3-aes-256-gcm","password":"$KEY","detour":"outer"},{"type":"shadowtls","tag":"outer","server":"edge.example","server_port":443,"version":3,"password":"tls-pw","tls":{"enabled":true,"server_name":"www.example.com","utls":{"enabled":true,"fingerprint":"firefox"}}}""",
            "server" to "edge.example", "plugin" to "shadow-tls", "plugin-opts.host" to "www.example.com", "plugin-opts.version" to 3, "client-fingerprint" to "firefox"),
        singBox("sing-box wireguard outbound", """{"type":"wireguard","tag":"n","server":"edge.example","server_port":51820,"local_address":["172.16.0.2/32","2001:db8::2/128"],"private_key":"$KEY","peer_public_key":"$PEER_KEY","reserved":[1,2,3],"mtu":1280}""",
            "ip" to "172.16.0.2/32", "reserved" to listOf(1, 2, 3)),
        Case("sing-box wireguard endpoint", SubscriptionFormat.SING_BOX_JSON, """{"endpoints":[{"type":"wireguard","tag":"n","address":["172.16.0.2/32"],"private_key":"$KEY","peers":[{"address":"edge.example","port":51820,"public_key":"$PEER_KEY","pre_shared_key":"$KEY","allowed_ips":["0.0.0.0/0"],"persistent_keepalive_interval":25}]}]}""",
            "server" to "edge.example", "pre-shared-key" to KEY, "persistent-keepalive" to 25),
        singBox("sing-box socks", """{"type":"socks","tag":"n","server":"edge.example","server_port":1080,"version":"5","username":"u","password":"p"}""", "username" to "u"),
        singBox("sing-box http", """{"type":"http","tag":"n","server":"edge.example","server_port":443,"username":"u","password":"p","headers":{"X-A":"b"},"tls":{"enabled":true,"server_name":"sni.example"}}""", "sni" to "sni.example", "headers.X-A" to "b"),
        singBox("sing-box ssh", """{"type":"ssh","tag":"n","server":"edge.example","server_port":22,"user":"root","password":"pw"}""", "username" to "root"),
    )

    val xray = listOf(
        xray("xray vless reality", """{"protocol":"vless","tag":"n","settings":{"vnext":[{"address":"edge.example","port":443,"users":[{"id":"$UUID","encryption":"none","flow":"xtls-rprx-vision"}]}]},"streamSettings":{"network":"raw","security":"reality","realitySettings":{"serverName":"www.example.com","fingerprint":"chrome","publicKey":"$REALITY_KEY","shortId":"ab"}}}""",
            "flow" to "xtls-rprx-vision", "reality-opts.short-id" to "ab", "servername" to "www.example.com"),
        xray("xray flat settings", """{"protocol":"vless","tag":"n","settings":{"address":"edge.example","port":443,"id":"$UUID","encryption":"none"},"streamSettings":{"security":"reality","realitySettings":{"password":"$REALITY_KEY"}}}""", "reality-opts.public-key" to REALITY_KEY),
        xray("xray ws", """{"protocol":"vless","tag":"n",$XRAY_USER,"streamSettings":{"network":"ws","security":"tls","tlsSettings":{"serverName":"sni.example","alpn":["http/1.1"],"allowInsecure":true},"wsSettings":{"path":"/ws","host":"cdn.example"}}}""",
            "ws-opts.headers.Host" to "cdn.example", "skip-cert-verify" to true),
        xray("xray httpupgrade", """{"protocol":"vless","tag":"n",$XRAY_USER,"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/up","host":"cdn.example"}}}""", "ws-opts.v2ray-http-upgrade" to true),
        xray("xray xhttp", """{"protocol":"vless","tag":"n",$XRAY_USER,"streamSettings":{"network":"xhttp","security":"tls","xhttpSettings":{"path":"/x","host":"cdn.example","mode":"auto","extra":{"scMinPostsIntervalMs":{"from":10,"to":50}}}}}""",
            "xhttp-opts.mode" to "auto", "xhttp-opts.sc-min-posts-interval-ms" to "10-50"),
        xray("xray grpc", """{"protocol":"trojan","tag":"n","settings":{"servers":[{"address":"edge.example","port":443,"password":"pw"}]},"streamSettings":{"network":"grpc","security":"tls","grpcSettings":{"serviceName":"svc"}}}""", "grpc-opts.grpc-service-name" to "svc"),
        xray("xray http disguise", """{"protocol":"vmess","tag":"n",$XRAY_USER,"streamSettings":{"network":"tcp","tcpSettings":{"header":{"type":"http","request":{"method":"GET","path":["/a"],"headers":{"Host":["a.example"]}}}}}}""",
            "network" to "http", "http-opts.path" to listOf("/a"), "http-opts.headers.Host" to listOf("a.example")),
        xray("xray kcp", """{"protocol":"vmess","tag":"n",$XRAY_USER,"streamSettings":{"network":"kcp","kcpSettings":{"seed":"s","header":{"type":"srtp"}}}}""", "mkcp-opts.header" to "srtp"),
        xray("xray shadowsocks", """{"protocol":"shadowsocks","tag":"n","settings":{"servers":[{"address":"edge.example","port":443,"method":"aes-256-gcm","password":"pw","uot":true}]}}""", "udp-over-tcp" to true),
        xray("xray socks", """{"protocol":"socks","tag":"n","settings":{"servers":[{"address":"edge.example","port":1080,"users":[{"user":"u","pass":"p"}]}]}}""", "username" to "u"),
        xray("xray wireguard", """{"protocol":"wireguard","tag":"n","settings":{"secretKey":"$KEY","address":["172.16.0.2/32"],"peers":[{"publicKey":"$PEER_KEY","endpoint":"edge.example:51820"}],"reserved":[1,2,3],"mtu":1280}}""", "public-key" to PEER_KEY),
        xray("xray hysteria", """{"protocol":"hysteria","tag":"n","settings":{"version":2,"address":"edge.example","port":443},"streamSettings":{"network":"hysteria","security":"tls","tlsSettings":{"serverName":"sni.example"},"hysteriaSettings":{"version":2,"auth":"pw"}}}""", "type" to "hysteria2", "password" to "pw"),
        Case("xray list of configurations with comments", SubscriptionFormat.V2RAY_JSON, """[
            // exported by a panel
            {"remarks":"Tokyo","outbounds":[{"protocol":"vless","tag":"proxy",$XRAY_USER},{"protocol":"freedom"},],},
        ]""", "name" to "Tokyo"),
    )

    val others = listOf(
        singBox("sing-box ssh with a key", """{"type":"ssh","tag":"n","server":"edge.example","server_port":22,"user":"root","private_key":["-----BEGIN EC PRIVATE KEY-----","$EC_KEY","-----END EC PRIVATE KEY-----"]}""",
            "private-key" to "-----BEGIN EC PRIVATE KEY-----\n$EC_KEY\n-----END EC PRIVATE KEY-----"),
        Case("sing-box Tailscale", SubscriptionFormat.SING_BOX_JSON, """{"endpoints":[{"type":"tailscale","tag":"n","auth_key":"tskey-example","control_url":"https://control.example","exit_node":"100.64.0.1","accept_routes":true}]}""",
            "type" to "tailscale", "control-url" to "https://control.example", "accept-routes" to true),
        Case("SIP008", SubscriptionFormat.SIP008_JSON, """{"version":1,"servers":[{"id":"x","remarks":"n","server":"edge.example","server_port":8388,"password":"pw","method":"aes-256-gcm","plugin":"v2ray-plugin","plugin_opts":"tls;host=cdn.example"}],"bytes_used":1}""",
            "plugin" to "v2ray-plugin", "plugin-opts.tls" to true),
        Case("WireGuard file", SubscriptionFormat.WIREGUARD_CONF, """
            # Warsaw
            [Interface]
            PrivateKey = $KEY
            Address = 172.16.0.2/32
            Address = 2001:db8::2/128
            DNS = 1.1.1.1, 2606:4700:4700::1111
            MTU = 1280
            [Peer]
            PublicKey = $PEER_KEY
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = [2001:db8::1]:51820
            PersistentKeepalive = 25
        """.trimIndent(), "name" to "Warsaw", "server" to "2001:db8::1", "ipv6" to "2001:db8::2/128", "dns" to listOf("1.1.1.1", "2606:4700:4700::1111"), "remote-dns-resolve" to true),
        Case("AmneziaWG file", SubscriptionFormat.WIREGUARD_CONF, """
            [Interface]
            PrivateKey = $KEY
            Address = 172.16.0.2
            Jc = 4
            Jmin = 40
            Jmax = 70
            S1 = 0
            H1 = 1
            H2 = 2
            H3 = 3
            H4 = 4
            [Peer]
            PublicKey = $PEER_KEY
            Endpoint = edge.example:51820
        """.trimIndent(), "amnezia-wg-option.jc" to 4, "amnezia-wg-option.h4" to "4"),
        Case("OpenVPN file with an account", SubscriptionFormat.OPENVPN_CONF, """
            # OVPN_ACCESS_SERVER_FRIENDLY_NAME=Warsaw
            client
            dev tun
            proto udp
            remote edge.example 1194 # first entry
            remote edge.example 1194
            cipher AES-256-CBC
            comp-lzo no
            keepalive 10 60
            auth-user-pass
            <auth-user-pass>
            alice
            p#w 1
            </auth-user-pass>
            <ca>
            Certificate: a readable dump
            -----BEGIN CERTIFICATE-----
            MIIBZjCCAQygAwIBAgIUcPbmzgbJ1VBeNZ4GltH95XvQYcMwCgYIKoZIzj0EAwIw
            GDEWMBQGA1UEAwwNV2VhdmUgdGVzdCBDQTAgFw0yNjEyMjMxNzIwMDVaGA8yMTI2
            MTEyOTE3MjAwNVowGDEWMBQGA1UEAwwNV2VhdmUgdGVzdCBDQTBZMBMGByqGSM49
            AgEGCCqGSM49AwEHA0IABAHcOphLfQyikGOaASGnpNJp3jSX+gp+eGGwaXsfvtNZ
            9cJl5stfq1ZyVMgA07oTn78mNvK6KeagHAKPbSWd4d6jMjAwMB0GA1UdDgQWBBS1
            VvDVpJC3tpUF4zig4Ed9z435rzAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMC
            A0gAMEUCIQDt4sO4Lk28wOsQgPM5j9i1YvnBMsSXagKeQ75zUconfAIgBLtg11aP
            bxMpXVGsoYGGOj3euLJru+Wq2XXTC1yYBg0=
            -----END CERTIFICATE-----
            </ca>
            key-direction 1
            <tls-auth>
            -----BEGIN OpenVPN Static key V1-----
            ${("11".repeat(16) + "\n            ").repeat(16).trim()}
            -----END OpenVPN Static key V1-----
            </tls-auth>
        """.trimIndent(), "name" to "Warsaw", "type" to "openvpn", "proto" to "udp", "port" to 1194, "auth" to "SHA1", "comp-lzo" to "yes",
            "username" to "alice", "password" to "p#w 1", "key-direction" to "1", "ping" to 10, "ping-restart" to 60, "cipher" to "AES-256-CBC",
            "data-ciphers" to listOf("AES-256-GCM", "AES-128-GCM", "CHACHA20-POLY1305", "AES-256-CBC")),
        Case("Clash MASQUE", SubscriptionFormat.CLASH_YAML, """
            proxies:
              - {name: n, type: masque, server: edge.example, port: 443, private-key: $EC_KEY, public-key: $EC_PEER_KEY, ip: 172.16.0.2/32, mtu: 1280, udp: true}
        """.trimIndent(), "type" to "masque", "public-key" to EC_PEER_KEY),
        Case("Clash Tailscale", SubscriptionFormat.CLASH_YAML, """
            proxies:
              - {name: n, type: tailscale, auth-key: tskey-example, hostname: weave, exit-node: 100.64.0.1, udp: true}
        """.trimIndent(), "type" to "tailscale", "exit-node" to "100.64.0.1"),
        Case("Clash YAML", SubscriptionFormat.CLASH_YAML, """
            proxies:
              - {name: n, type: hysteria2, server: edge.example, port: 443, password: pw}
        """.trimIndent(), "type" to "hysteria2"),
    )

    val all: List<Case> get() = links + singBox + xray + others

    private fun percent(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
