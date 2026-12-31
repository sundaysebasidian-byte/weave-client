import WeaveCoreRuntime
import CWeaveHTTP
import Foundation

typealias SubscriptionHostResolver = @Sendable (String) async throws -> [String]

final class SubscriptionFetchOperation: @unchecked Sendable {
    private let request: OpaquePointer
    private let lock = NSLock()
    private let hostResolver: SubscriptionHostResolver?
    private let headers: [String]
    private let proxy: (@Sendable (URL) -> String?)?
    private var started = false

    /// `headers` go to the subscription's own host only. `proxy` names the proxy to try when the
    /// server cannot be reached directly.
    init(options: WeaveHTTPOptions? = nil, userAgent: String = "", headers: [String: [String]] = [:],
         hostResolver: SubscriptionHostResolver? = nil, proxy: (@Sendable (URL) -> String?)? = nil) throws {
        self.hostResolver = hostResolver
        self.proxy = proxy
        self.headers = headers.flatMap { name, values in values.compactMap { Self.header(name, $0) } }.sorted()
        var options = options ?? WeaveHTTPOptions()
        let created: OpaquePointer? = userAgent.isEmpty ? weave_http_create(&options) : userAgent.withCString {
            options.user_agent = $0
            return weave_http_create(&options)
        }
        guard let created else { throw WeaveMacError.message("无法初始化 HTTPS 请求") }
        request = created
    }

    deinit { weave_http_destroy(request) }

    private static func header(_ name: String, _ value: String) -> String? {
        let token = Set("!#$%&'*+-.^_`|~0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".utf8)
        let reserved: Set<String> = ["host", "content-length", "transfer-encoding", "connection", "accept-encoding", "expect", "upgrade", "te", "trailer"]
        guard !name.isEmpty, name.utf8.allSatisfy(token.contains), !reserved.contains(name.lowercased()), !name.lowercased().hasPrefix("proxy-"),
              !value.isEmpty, value.utf8.count <= 4_096, value.utf8.allSatisfy({ (0x20...0x7E).contains($0) }) else { return nil }
        return "\(name): \(value)"
    }

    /// The server was never reached, so another way there may still work.
    private struct Unreachable: Error {
        let reason: WeaveMacError
        init(_ message: String) { reason = .message(message) }
    }

    struct Fetched: Sendable {
        let url: URL
        let payload: String
        let usage: String?
        let updateInterval: String?
    }

    func fetch(_ url: URL) async throws -> Fetched {
        guard lock.withLock({
            if started { return false }
            started = true
            return true
        }) else { throw WeaveMacError.message("订阅请求不能重复使用") }
        return try await withTaskCancellationHandler {
            do { return try await fetchAnyWay(url) }
            catch {
                try Task.checkCancellation()
                throw (error as? Unreachable)?.reason ?? error
            }
        } onCancel: {
            weave_http_cancel(self.request)
        }
    }

    private func fetchAnyWay(_ url: URL) async throws -> Fetched {
        let deadline = ContinuousClock.now.advanced(by: .seconds(60))
        let route = proxy?(url)
        // With another way to try, do not wait long for a blocked one.
        weave_http_set_connect_timeout(request, route == nil ? 15_000 : 6_000)
        do { return try await fetchValidated(url, deadline: deadline, direct: true) }
        catch let direct as Unreachable {
            guard let route, !weave_http_cancelled(request) else { throw direct }
            guard weave_http_set_proxy(request, route) else { throw direct }
            weave_http_set_connect_timeout(request, 15_000)
            do { return try await fetchValidated(url, deadline: deadline, direct: false) }
            catch is Unreachable { throw direct }
        }
    }

    private struct Response: Sendable {
        let status: Int
        let redirect: String?
        let body: Data
        let usage: String?
        let interval: String?
    }

    private func perform(_ url: URL, timeout: Int, resolved: String?) async throws -> Response {
        try await withCheckedThrowingContinuation { continuation in
            // Blocking socket/TLS I/O must not occupy Swift's cooperative executor.
            DispatchQueue.global(qos: .userInitiated).async {
                continuation.resume(with: Result {
                    let result = url.absoluteString.withCString { urlPointer in
                        if let resolved {
                            return resolved.withCString { weave_http_perform(self.request, urlPointer, timeout, $0) }
                        }
                        return weave_http_perform(self.request, urlPointer, timeout, nil)
                    }
                    switch result {
                    case WEAVE_HTTP_OK: break
                    case WEAVE_HTTP_CANCELLED: throw CancellationError()
                    case WEAVE_HTTP_TOO_LARGE: throw WeaveMacError.message("订阅响应超过 5 MiB 或响应头超过安全限制")
                    case WEAVE_HTTP_PRIVATE_ADDRESS: throw Unreachable("订阅连接目标是本机、内网或保留地址，已阻止连接")
                    case WEAVE_HTTP_TLS_FAILED: throw Unreachable("订阅 HTTPS 证书或 TLS 连接校验失败")
                    case WEAVE_HTTP_TIMEOUT: throw Unreachable("订阅下载超时")
                    default: throw Unreachable("订阅 HTTPS 连接失败，请检查网络和服务器状态")
                    }
                    let size = weave_http_body_size(self.request)
                    return Response(status: weave_http_status(self.request),
                                    redirect: weave_http_redirect(self.request).map { String(cString: $0) },
                                    body: size == 0 ? Data() : Data(bytes: weave_http_body(self.request)!, count: size),
                                    usage: weave_http_usage(self.request).map { String(cString: $0) },
                                    interval: weave_http_update_interval(self.request).map { String(cString: $0) })
                })
            }
        }
    }

    private func fetchValidated(_ initialURL: URL, deadline: ContinuousClock.Instant, direct: Bool) async throws -> Fetched {
        var url = initialURL
        for redirect in 0...5 {
            if weave_http_cancelled(request) { throw CancellationError() }
            guard ContinuousClock.now < deadline else { throw WeaveMacError.message("订阅下载超时") }
            url = try DirectSubscriptionImporter.validateRemoteURL(url.absoluteString)
            var resolved: String?
            weave_http_clear_headers(request)
            if url.host == initialURL.host, url.port == initialURL.port {
                guard headers.allSatisfy({ weave_http_add_header(request, $0) }) else { throw WeaveMacError.message("无法初始化 HTTPS 请求") }
            }
            if direct, let hostResolver, let host = url.host {
                let addresses: [String]
                do { addresses = try await hostResolver(host) }
                catch {
                    try Task.checkCancellation()
                    throw Unreachable(describe(error))
                }
                try Task.checkCancellation()
                guard addresses.count <= 32, !addresses.isEmpty,
                      addresses.allSatisfy({ $0.withCString { weave_http_is_public_ip($0) } }) else {
                    throw Unreachable("核心 DNS 未返回有效的公网地址，已阻止订阅连接")
                }
                resolved = "\(host):\(url.port ?? 443):" + addresses.map { $0.contains(":") ? "[\($0)]" : $0 }.joined(separator: ",")
            }
            weave_http_allow_synthetic_address(request, resolved == nil && !Self.isAddress(url.host ?? ""))
            let remaining = ContinuousClock.now.duration(to: deadline)
            guard remaining > .zero else { throw WeaveMacError.message("订阅下载超时") }
            let milliseconds = max(1, Int(remaining.components.seconds * 1_000 + remaining.components.attoseconds / 1_000_000_000_000_000))
            let response = try await perform(url, timeout: milliseconds, resolved: resolved)
            let status = response.status
            if [301, 302, 303, 307, 308].contains(status) {
                guard redirect < 5, let location = response.redirect else {
                    throw WeaveMacError.message("订阅重定向无效或次数过多")
                }
                url = try DirectSubscriptionImporter.validateRemoteURL(location)
                continue
            }
            guard (200..<300).contains(status) else {
                throw WeaveMacError.message(L("订阅服务器返回 HTTP %@", status))
            }
            let bytes = response.body
            // Foundation's own decoder drops a byte order mark, which would then look like damage.
            let payload = String(decoding: bytes, as: UTF8.self)
            guard Data(payload.utf8) == bytes else {
                throw WeaveMacError.message("订阅响应不是严格 UTF-8 文本")
            }
            if weave_http_cancelled(request) { throw CancellationError() }
            return Fetched(url: url, payload: payload, usage: response.usage, updateInterval: response.interval)
        }
        throw WeaveMacError.message("订阅重定向次数过多")
    }

    private static func isAddress(_ host: String) -> Bool {
        var storage = in6_addr()
        return host.withCString { inet_pton(AF_INET, $0, &storage) == 1 || inet_pton(AF_INET6, $0, &storage) == 1 }
    }
}

/// The proxy this Mac is set to use, as another proxy app or the person configured it.
enum SystemProxyRoute {
    static func proxy(for url: URL) -> String? {
        guard let settings = CFNetworkCopySystemProxySettings()?.takeRetainedValue(),
              let proxies = CFNetworkCopyProxiesForURL(url as CFURL, settings).takeRetainedValue() as? [[String: Any]] else { return nil }
        return proxies.lazy.compactMap(address).first
    }

    static func address(_ proxy: [String: Any]) -> String? {
        guard let type = proxy[kCFProxyTypeKey as String] as? String, let host = proxy[kCFProxyHostNameKey as String] as? String, !host.isEmpty,
              let port = (proxy[kCFProxyPortNumberKey as String] as? NSNumber)?.intValue, (1...65_535).contains(port) else { return nil }
        let written = host.contains(":") ? "[\(host)]" : host
        switch type as CFString {
        case kCFProxyTypeHTTPS, kCFProxyTypeHTTP: return "http://\(written):\(port)"
        case kCFProxyTypeSOCKS: return "socks5h://\(written):\(port)"
        default: return nil
        }
    }
}
