package io.weave.client.subscription.convert

/**
 * What the bundled core accepts for each outbound type that Weave writes itself.
 *
 * This table is the only place that knows core-specific spellings. `CoreSchemaTest` compares it with
 * the options extracted from the pinned core source, so a core upgrade that renames or removes
 * something fails a unit test instead of a user's connection. See docs/CORE_AND_SUBSCRIPTIONS.md.
 */
internal enum class CoreProtocol(
    val type: String,
    /** The key holding the TLS server name. The core ignores the wrong spelling without a warning. */
    val serverNameKey: String? = null,
    /** The protocol also exists without TLS, so TLS has to be switched on. */
    val optionalTls: Boolean = false,
    /** The core refuses UDP through the node unless the node asks for it. */
    val udpSwitch: Boolean = false,
    /** The TLS client can imitate a browser. */
    val clientFingerprint: Boolean = false,
    /** Other protocols would ignore the keys and meet a server that only speaks REALITY. */
    val reality: Boolean = false,
    /** Any other transport is not an error for the core: it silently connects with plain TCP. */
    val transports: Set<Transport.Kind> = setOf(Transport.Kind.TCP),
) {
    SHADOWSOCKS("ss", udpSwitch = true, clientFingerprint = true),
    SHADOWSOCKS_R("ssr", udpSwitch = true),
    SOCKS5("socks5", optionalTls = true),
    HTTP("http", serverNameKey = "sni", optionalTls = true),
    VMESS(
        "vmess", serverNameKey = "servername", optionalTls = true, udpSwitch = true, clientFingerprint = true, reality = true,
        transports = setOf(
            Transport.Kind.TCP, Transport.Kind.HTTP, Transport.Kind.H2, Transport.Kind.WEBSOCKET,
            Transport.Kind.HTTP_UPGRADE, Transport.Kind.GRPC, Transport.Kind.KCP,
        ),
    ),
    VLESS(
        "vless", serverNameKey = "servername", optionalTls = true, udpSwitch = true, clientFingerprint = true, reality = true,
        transports = setOf(
            Transport.Kind.TCP, Transport.Kind.HTTP, Transport.Kind.H2, Transport.Kind.WEBSOCKET,
            Transport.Kind.HTTP_UPGRADE, Transport.Kind.GRPC, Transport.Kind.XHTTP,
        ),
    ),
    TROJAN(
        "trojan", serverNameKey = "sni", udpSwitch = true, clientFingerprint = true, reality = true,
        transports = setOf(
            Transport.Kind.TCP, Transport.Kind.WEBSOCKET, Transport.Kind.HTTP_UPGRADE, Transport.Kind.GRPC,
        ),
    ),
    ANYTLS("anytls", serverNameKey = "sni", udpSwitch = true, clientFingerprint = true),
    HYSTERIA("hysteria", serverNameKey = "sni"),
    HYSTERIA2("hysteria2", serverNameKey = "sni"),
    TUIC("tuic", serverNameKey = "sni"),
    WIREGUARD("wireguard", udpSwitch = true),
    SNELL("snell"),
    MIERU("mieru", udpSwitch = true),
    SSH("ssh"),
    OPENVPN("openvpn", udpSwitch = true),
    TAILSCALE("tailscale", udpSwitch = true),
}
