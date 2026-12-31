import Foundation

let unsupportedTransport = "该 V2Ray 传输方式暂不支持，请导出 Clash YAML 或节点链接"
let unsupportedPlugin = "暂不支持带 plugin 参数的 Shadowsocks URI，请导入 Clash YAML"

/// How a node's stream is carried. The only code that writes `network` and the `*-opts` maps.
struct Transport {
    enum Kind: Hashable { case tcp, http, h2, webSocket, httpUpgrade, grpc, xhttp, kcp, quic, unknown }

    var kind: Kind
    var path: String? = nil
    var hosts: [String] = []
    var headers = Fields()
    var serviceName: String? = nil
    var method: String? = nil
    var earlyData: Int? = nil
    var earlyDataHeader: String? = nil
    /// mKCP.
    var seed: String? = nil
    var header: String? = nil
    /// Complete core `xhttp-opts` besides path and host.
    var xhttp = Fields()

    /// Names used by links, V2Ray, Xray and sing-box for the same transports.
    static func kind(of name: String?, header: String? = nil) -> Kind {
        switch (name ?? "").trimmingCharacters(in: .whitespaces).lowercased() {
        case "", "tcp", "raw", "none": header?.lowercased() == "http" ? .http : .tcp
        case "http", "h2": .h2
        case "ws", "websocket": .webSocket
        case "httpupgrade": .httpUpgrade
        case "grpc", "gun": .grpc
        case "xhttp", "splithttp": .xhttp
        case "kcp", "mkcp": .kcp
        case "quic": .quic
        default: .unknown
        }
    }

    /// Call after TLS: hosts fall back to the TLS server name, as in Xray.
    func apply(to node: ProxyNode) throws {
        guard node.proto.transports.contains(kind) else { throw node.reject(.option, unsupportedTransport) }
        let serverName = node.proto.serverNameKey.flatMap { node[$0]?.string }
        var others = headers
        others["Host"] = nil
        switch kind {
        case .tcp:
            break
        case .http:
            node.set("network", "http")
            var listed = Fields()
            for (key, value) in others.pairs { listed[key] = .list([value]) }
            listed["Host"] = NodeValue(allHosts)
            node.set("http-opts", .map([
                "method": NodeValue(method),
                "path": NodeValue(path.map { $0.split(separator: ",", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) } } ?? ["/"]),
                "headers": .map(listed),
            ]))
        case .h2:
            node.set("network", "h2")
            // The core would otherwise announce www.example.com.
            let names = allHosts.isEmpty ? [serverName ?? node["server"]?.string].compactMap { $0 } : allHosts
            node.set("h2-opts", .map(["host": NodeValue(names), "path": .string(path ?? "/")]))
        case .webSocket, .httpUpgrade:
            let upgrade = kind == .httpUpgrade
            node.set("network", "ws")
            var listed = others
            listed["Host"] = NodeValue(hostList.first ?? serverName)
            var options: Fields = ["path": NodeValue(path), "headers": .map(listed)]
            if upgrade {
                options["v2ray-http-upgrade"] = true
                if earlyData != nil { options["v2ray-http-upgrade-fast-open"] = true }
            } else if let earlyData, earlyData > 0 {
                options["max-early-data"] = .int(earlyData)
                options["early-data-header-name"] = NodeValue(earlyDataHeader)
            }
            node.set("ws-opts", .map(options))
        case .grpc:
            node.set("network", "grpc")
            node.set("grpc-opts", .map(["grpc-service-name": NodeValue(serviceName)]))
        case .xhttp:
            node.set("network", "xhttp")
            var options: Fields = ["path": NodeValue(path), "host": NodeValue(hostList.first), "headers": .map(others)]
            options.merge(xhttp)
            node.set("xhttp-opts", .map(options))
        case .kcp:
            node.set("network", "kcp")
            node.set("mkcp-opts", .map(["seed": NodeValue(seed), "header": NodeValue(header == "none" ? nil : header)]))
        case .quic, .unknown:
            throw node.reject(.option, unsupportedTransport)
        }
    }

    private var hostList: [String] { hosts.isEmpty ? [headers["Host"]?.string].compactMap { $0 } : hosts }

    /// Only the two HTTP transports pick one of several names, which links separate with commas.
    private var allHosts: [String] {
        hostList.flatMap { $0.split(separator: ",") }.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }
}

/// TLS of one node, independent of the format it came from. The only code that writes core TLS keys.
struct TLSSettings {
    static let defaultBrowser = "chrome"
    private static let browsers = ["chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "randomized", "random"]

    var serverName: String? = nil
    var alpn: [String] = []
    var insecure = false
    /// Browser imitated by the handshake.
    var clientFingerprint: String? = nil
    /// SHA-256 of the server certificate, as hex or Base64.
    var certificatePin: String? = nil
    var reality: (publicKey: String, shortID: String?)? = nil
    var ech: String? = nil
    var clientCertificate: String? = nil
    var clientKey: String? = nil

    /// `security`, `encryption` and similar fields all use the same words for "no".
    static func isOff(_ value: String?) -> Bool {
        guard let value, value.contains(where: { !$0.isWhitespace }) else { return true }
        return value.lowercased() == "none" || value == "0" || value.lowercased() == "false"
    }

    func apply(to node: ProxyNode) throws {
        if reality != nil && !node.proto.reality { throw node.reject(.option, unsupportedTransport) }
        if node.proto.optionalTLS { node.set("tls", .bool(true)) }
        if let key = node.proto.serverNameKey { node.set(key, serverName) }
        for (key, value) in try fields(node).pairs where key != "client-fingerprint" || node.proto.clientFingerprint {
            node.set(key, value)
        }
    }

    /// Everything except the switch and the server name, whose spelling depends on the protocol.
    func fields(_ node: ProxyNode) throws -> Fields {
        var result = Fields()
        result["alpn"] = NodeValue(alpn)
        if insecure { result["skip-cert-verify"] = true }
        result["fingerprint"] = NodeValue(try certificatePin.flatMap { try pinned($0, node) })
        result["client-fingerprint"] = NodeValue(browser)
        result["certificate"] = NodeValue(clientCertificate)
        result["private-key"] = NodeValue(clientKey)
        if let reality {
            result["reality-opts"] = .map(["public-key": .string(Self.urlSafeKey(reality.publicKey)), "short-id": NodeValue(reality.shortID)])
        }
        if let echOptions { result["ech-opts"] = .map(echOptions) }
        return result
    }

    private var browser: String? {
        let asked = (clientFingerprint ?? "").trimmingCharacters(in: .whitespaces).lowercased()
        // REALITY handshakes are impossible without a uTLS fingerprint.
        if asked.isEmpty || asked == "none" { return reality != nil ? Self.defaultBrowser : nil }
        if Self.browsers.contains(asked) { return asked }
        // Names such as hellochrome_120 exist only in other cores.
        return Self.browsers.first { asked.contains($0) } ?? Self.defaultBrowser
    }

    private func pinned(_ value: String, _ node: ProxyNode) throws -> String? {
        let pin = (value.split(separator: ",", omittingEmptySubsequences: false).first.map(String.init) ?? "").trimmingCharacters(in: .whitespaces)
        let hex = pin.replacingOccurrences(of: ":", with: "")
        if hex.utf8.count == 64, hex.allSatisfy(\.isHexDigit) { return hex.lowercased() }
        if let bytes = Data(base64Encoded: pin), bytes.count == 32 {
            return bytes.map { ($0 < 16 ? "0" : "") + String($0, radix: 16) }.joined()
        }
        // Without the pin the normal certificate check still applies, unless that is off as well.
        if insecure { throw node.reject(.option, unsupportedTransport) }
        return nil
    }

    private var echOptions: Fields? {
        guard let value = ech?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        if Data(base64Encoded: value) != nil { return ["enable": true, "config": .string(value)] }
        // Xray also accepts "name+https://resolver"; the core asks its own resolver for that name.
        let name = value.contains("+") ? value.split(separator: "+", omittingEmptySubsequences: false).first.map(String.init) : nil
        return ["enable": true, "query-server-name": NodeValue(name?.contains("://") == true ? nil : name)]
    }

    private static func urlSafeKey(_ value: String) -> String {
        var key = value.trimmingCharacters(in: .whitespacesAndNewlines)
        while key.hasSuffix("=") { key.removeLast() }
        return key.replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
    }
}

/// Translates Xray's XHTTP settings, which links carry in `extra` and configurations in `xhttpSettings`.
enum XHTTPOptions {
    private static let names: [(String, String)] = [
        ("mode", "mode"), ("xPaddingBytes", "x-padding-bytes"), ("xPaddingKey", "x-padding-key"),
        ("xPaddingHeader", "x-padding-header"), ("xPaddingPlacement", "x-padding-placement"),
        ("xPaddingMethod", "x-padding-method"), ("uplinkHTTPMethod", "uplink-http-method"),
        ("uplinkHttpMethod", "uplink-http-method"), ("sessionPlacement", "session-placement"),
        ("sessionIDPlacement", "session-placement"), ("sessionKey", "session-key"), ("sessionIDKey", "session-key"),
        ("sessionIDTable", "session-table"), ("sessionIDLength", "session-length"), ("seqPlacement", "seq-placement"),
        ("seqKey", "seq-key"), ("uplinkDataPlacement", "uplink-data-placement"), ("uplinkDataKey", "uplink-data-key"),
        ("uplinkChunkSize", "uplink-chunk-size"), ("scMaxEachPostBytes", "sc-max-each-post-bytes"),
        ("scMinPostsIntervalMs", "sc-min-posts-interval-ms"),
    ]
    private static let reuseNames: [(String, String)] = [
        ("maxConcurrency", "max-concurrency"), ("maxConnections", "max-connections"),
        ("cMaxReuseTimes", "c-max-reuse-times"), ("hMaxRequestTimes", "h-max-request-times"),
        ("hMaxReusableSecs", "h-max-reusable-secs"),
    ]

    static func read(_ settings: Fields, _ node: ProxyNode) throws -> Fields {
        var result = Fields()
        for (source, target) in names { if let value = range(settings[source]) { result[target] = .string(value) } }
        if settings.flag("noGRPCHeader") { result["no-grpc-header"] = true }
        if settings.flag("xPaddingObfsMode") { result["x-padding-obfs-mode"] = true }
        if let xmux = settings.obj("xmux") { result["reuse-settings"] = .map(reuse(xmux)) }
        if let download = settings.obj("downloadSettings") { result["download-settings"] = .map(try self.download(download, node)) }
        return result
    }

    private static func reuse(_ settings: Fields) -> Fields {
        var result = Fields()
        for (source, target) in reuseNames { if let value = range(settings[source]) { result[target] = .string(value) } }
        if let period = settings.int("hKeepAlivePeriod") { result["h-keep-alive-period"] = .int(period) }
        return result
    }

    /// Downloads may use another server, so this is a small node of its own.
    private static func download(_ stream: Fields, _ node: ProxyNode) throws -> Fields {
        var result: Fields = ["server": NodeValue(stream.text("address")), "port": NodeValue(stream.int("port"))]
        if let tls = try XrayReader.tls(stream) {
            result["tls"] = true
            result["servername"] = NodeValue(tls.serverName)
            result.merge(try tls.fields(node))
        }
        guard let settings = stream.obj("xhttpSettings") ?? stream.obj("splithttpSettings") else { return result }
        result["path"] = NodeValue(settings.text("path"))
        result["host"] = NodeValue(settings.text("host"))
        result["headers"] = NodeValue(settings.obj("headers")?.headers())
        if let xmux = settings.obj("extra")?.obj("xmux") ?? settings.obj("xmux") { result["reuse-settings"] = .map(reuse(xmux)) }
        return result
    }

    /// Xray writes numbers, "1-10" and {"from":1,"to":10} interchangeably.
    private static func range(_ value: NodeValue?) -> String? {
        if case let .map(bounds) = value {
            guard let from = bounds["from"]?.text, let to = bounds["to"]?.text else { return nil }
            return "\(from)-\(to)"
        }
        return value?.text
    }
}
