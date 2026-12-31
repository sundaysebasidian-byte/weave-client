import Darwin
import Foundation

/// Android's "network and privacy check": the exit addresses, whether names resolve through Weave,
/// and whether common services answer. Runs only when asked and keeps nothing.
struct NetworkCheck: Sendable {
    struct Exit: Equatable, Sendable {
        var ipv4: String?
        var ipv6: String?
        var country: String?
        var city: String?
        var network: String?
    }

    struct Site: Identifiable, Sendable {
        let id: String
        let name: String
        let url: String
        /// Read the two letter country from Cloudflare's trace text.
        var trace = false
    }

    enum SiteResult: Equatable, Sendable {
        case reachable(milliseconds: Int, country: String?)
        case limited(status: Int)
        case unreachable
    }

    static let ipv4URL = "https://api4.ipify.org?format=json"
    static let ipv6URL = "https://api6.ipify.org?format=json"
    static let detailsURL = "https://ipwho.is/"
    static let sites = [
        Site(id: "google", name: "Google", url: "https://www.google.com/generate_204"),
        Site(id: "youtube", name: "YouTube", url: "https://www.youtube.com/"),
        Site(id: "gpt", name: "ChatGPT", url: "https://chatgpt.com/cdn-cgi/trace", trace: true),
        Site(id: "claude", name: "Claude", url: "https://claude.ai/cdn-cgi/trace", trace: true),
        Site(id: "x", name: "X", url: "https://x.com/"),
        Site(id: "tiktok", name: "TikTok", url: "https://www.tiktok.com/"),
        Site(id: "netflix", name: "Netflix", url: "https://www.netflix.com/title/80057281"),
        Site(id: "facebook", name: "Facebook", url: "https://www.facebook.com/"),
        Site(id: "disney", name: "Disney+", url: "https://www.disneyplus.com/"),
    ]

    var makeSession: @Sendable () -> URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 8
        configuration.timeoutIntervalForResource = 10
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        // URLSession follows the system proxy, so this measures what other apps get.
        return URLSession(configuration: configuration)
    }

    func exit() async -> Exit {
        let session = makeSession()
        defer { session.finishTasksAndInvalidate() }
        async let v4 = address(Self.ipv4URL, session: session)
        async let v6 = address(Self.ipv6URL, session: session)
        async let details = data(Self.detailsURL, session: session)
        var result = Exit(ipv4: await v4, ipv6: await v6)
        if let body = await details { Self.apply(details: body, to: &result) }
        return result
    }

    static func apply(details body: Data, to exit: inout Exit) {
        struct Reply: Decodable {
            struct Connection: Decodable { let asn: Int?; let org: String? }
            let success: Bool?
            let country: String?
            let city: String?
            let connection: Connection?
        }
        guard let reply = try? JSONDecoder().decode(Reply.self, from: body), reply.success != false else { return }
        exit.country = reply.country
        exit.city = reply.city
        let parts = [reply.connection?.asn.map { "AS\($0)" }, reply.connection?.org].compactMap { $0 }
        exit.network = parts.isEmpty ? nil : String(parts.joined(separator: " ").prefix(120))
    }

    static func address(from body: Data) -> String? {
        struct Reply: Decodable { let ip: String }
        guard let ip = (try? JSONDecoder().decode(Reply.self, from: body))?.ip, ip.utf8.count <= 45,
              ip.utf8.allSatisfy({ (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0) || $0 == 46 || $0 == 58 }) else {
            return nil
        }
        return ip
    }

    private func address(_ url: String, session: URLSession) async -> String? {
        await data(url, session: session).flatMap(Self.address(from:))
    }

    private func data(_ url: String, session: URLSession) async -> Data? {
        guard let url = URL(string: url), let (body, response) = try? await session.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200, body.count <= 64 * 1024 else { return nil }
        return body
    }

    func probe(_ site: Site) async -> SiteResult {
        guard let url = URL(string: site.url) else { return .unreachable }
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        if !site.trace { request.setValue("bytes=0-0", forHTTPHeaderField: "Range") }
        let start = ContinuousClock.now
        do {
            // Only the answer is needed; the page itself is not read.
            let (bytes, response) = try await session.bytes(for: request)
            let elapsed = start.duration(to: .now).components
            let milliseconds = Int(elapsed.seconds * 1000 + elapsed.attoseconds / 1_000_000_000_000_000)
            guard let status = (response as? HTTPURLResponse)?.statusCode else { return .unreachable }
            guard (200..<300).contains(status) else { return .limited(status: status) }
            guard site.trace else { return .reachable(milliseconds: milliseconds, country: nil) }
            var text: [UInt8] = []
            for try await byte in bytes {
                text.append(byte)
                if text.count >= 2048 { break }
            }
            return .reachable(milliseconds: milliseconds, country: Self.country(fromTrace: String(decoding: text, as: UTF8.self)))
        } catch {
            return .unreachable
        }
    }

    static func country(fromTrace text: String) -> String? {
        text.split(separator: "\n").first { $0.hasPrefix("loc=") }
            .map { String($0.dropFirst(4)) }
            .flatMap { $0.count == 2 && $0.allSatisfy(\.isUppercase) ? $0 : nil }
    }

    /// With TUN the core answers every name with an address from its own range.
    static func resolvesThroughWeave() async -> Bool? {
        await Task.detached { () -> Bool? in
            var hints = addrinfo()
            hints.ai_family = AF_INET
            hints.ai_socktype = SOCK_STREAM
            var result: UnsafeMutablePointer<addrinfo>?
            guard getaddrinfo("www.example.com", nil, &hints, &result) == 0, let first = result else { return nil }
            defer { freeaddrinfo(first) }
            guard let address = first.pointee.ai_addr else { return nil }
            let value = address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            return isCoreAddress(value)
        }.value
    }

    /// 198.18.0.0/15
    static func isCoreAddress(_ value: UInt32) -> Bool { value >> 17 == 0xC612_0000 >> 17 }
}
