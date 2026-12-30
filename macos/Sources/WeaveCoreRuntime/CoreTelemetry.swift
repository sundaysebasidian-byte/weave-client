import Foundation

/// Live readings from the session's own core, over its authenticated loopback controller.
package struct CoreTelemetry: Sendable {
    private static let probeURL = "https://www.gstatic.com/generate_204"
    private let port: UInt16
    private let secret: String
    private let target: String

    package init(runtime: MacRuntime) {
        port = runtime.controllerPort
        secret = runtime.secret
        target = runtime.target
    }

    /// Bytes moved during the last second. The core streams one line per second.
    package func traffic() async throws -> (upload: UInt32, download: UInt32) {
        struct Line: Decodable { let up: Int64; let down: Int64 }
        let session = Self.session(timeout: 4)
        defer { session.invalidateAndCancel() }
        let (stream, response) = try await session.bytes(for: request("/traffic"))
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw WeaveMacError.message("核心流量读数不可用") }
        for try await text in stream.lines {
            let line = try JSONDecoder().decode(Line.self, from: Data(text.utf8))
            return (UInt32(clamping: line.up), UInt32(clamping: line.down))
        }
        throw WeaveMacError.message("核心流量读数不可用")
    }

    /// One small request through the current exit. Zero means it did not get through.
    package func latency() async -> UInt32 {
        struct Reply: Decodable { let delay: UInt32 }
        let session = Self.session(timeout: 7)
        defer { session.invalidateAndCancel() }
        let query = [URLQueryItem(name: "url", value: Self.probeURL), URLQueryItem(name: "timeout", value: "5000")]
        guard let (data, response) = try? await session.data(for: request("/proxies/\(target)/delay", query: query)),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return 0 }
        return reply.delay
    }

    private func request(_ path: String, query: [URLQueryItem] = []) -> URLRequest {
        var components = URLComponents(string: "http://127.0.0.1:\(port)")!
        components.path = path
        if !query.isEmpty { components.queryItems = query }
        var request = URLRequest(url: components.url!)
        request.setValue("Bearer \(secret)", forHTTPHeaderField: "Authorization")
        return request
    }

    private static func session(timeout: TimeInterval) -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.connectionProxyDictionary = ["HTTPEnable": 0, "HTTPSEnable": 0, "SOCKSEnable": 0]
        configuration.timeoutIntervalForRequest = timeout
        configuration.timeoutIntervalForResource = timeout
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        return URLSession(configuration: configuration)
    }
}
