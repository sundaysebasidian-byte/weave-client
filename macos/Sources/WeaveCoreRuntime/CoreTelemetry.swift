import Foundation
import WeaveCoreBroker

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
    package func latency() async -> UInt32 { await latency(of: target) }

    /// The same request through any proxy or group of the running configuration.
    package func latency(of proxy: String) async -> UInt32 {
        struct Reply: Decodable { let delay: UInt32 }
        let session = Self.session(timeout: 7)
        defer { session.invalidateAndCancel() }
        let query = [URLQueryItem(name: "url", value: Self.probeURL), URLQueryItem(name: "timeout", value: "5000")]
        var name = CharacterSet.urlPathAllowed
        name.remove(charactersIn: "/")
        guard let encoded = proxy.addingPercentEncoding(withAllowedCharacters: name),
              let (data, response) = try? await session.data(for: request(encoded: "/proxies/\(encoded)/delay", query: query)),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return 0 }
        return reply.delay
    }

    /// The busiest connections first, cut to what one reply can carry.
    package func connections() async throws -> [CoreConnection] {
        let session = Self.session(timeout: 4)
        defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request("/connections"))
        guard (response as? HTTPURLResponse)?.statusCode == 200, data.count <= 8 * 1024 * 1024 else {
            throw WeaveMacError.message("核心连接列表不可用")
        }
        return try Self.parseConnections(data)
    }

    package static func parseConnections(_ data: Data) throws -> [CoreConnection] {
        struct Reply: Decodable {
            struct Metadata: Decodable {
                let network: String?
                let destinationIP: String?
                let destinationPort: String?
                let host: String?
                let processPath: String?
            }
            struct Connection: Decodable {
                let id: String
                let metadata: Metadata
                let upload: UInt64?
                let download: UInt64?
                let start: String?
                let chains: [String]?
                let rule: String?
                let rulePayload: String?
            }
            let connections: [Connection]?
        }
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let all = try JSONDecoder().decode(Reply.self, from: data).connections ?? []
        let busiest = all.map { item -> (bytes: UInt64, connection: CoreConnection) in
            let upload: UInt64 = item.upload ?? 0
            let download: UInt64 = item.download ?? 0
            let name: String = item.metadata.host ?? ""
            let host: String = name.isEmpty ? item.metadata.destinationIP ?? "" : name
            // Fractions of a second beyond milliseconds are not accepted by the formatter.
            var started: UInt64 = 0
            if let text = item.start?.replacingOccurrences(of: #"\.\d+"#, with: ".000", options: .regularExpression),
               let date = formatter.date(from: text) {
                started = UInt64(max(0, date.timeIntervalSince1970))
            }
            let rule: String = [item.rule ?? "", item.rulePayload ?? ""].filter { !$0.isEmpty }.joined(separator: " ")
            let port: UInt16 = UInt16(item.metadata.destinationPort ?? "") ?? 0
            let exit: String = item.chains?.first ?? ""
            let connection = CoreConnection(
                id: clipped(item.id, 64), host: clipped(host, 253), port: port,
                network: clipped(item.metadata.network ?? "", 8),
                process: clipped(item.metadata.processPath ?? "", 1024),
                exit: clipped(exit, 340), rule: clipped(rule, 320),
                upload: upload, download: download, started: started)
            return (upload &+ download, connection)
        }
        return busiest.sorted { $0.bytes > $1.bytes }.prefix(CoreConnection.maxCount).map(\.connection)
    }

    private static func clipped(_ value: String, _ limit: Int) -> String {
        var result = value.replacingOccurrences(of: "\0", with: "")
        while result.utf8.count > limit { result.removeLast() }
        return result
    }

    /// Closes one connection, or all of them.
    package func close(connection id: String?) async throws {
        let session = Self.session(timeout: 4)
        defer { session.invalidateAndCancel() }
        var deletion = request(id.map { "/connections/\($0)" } ?? "/connections")
        deletion.httpMethod = "DELETE"
        let (_, response) = try await session.data(for: deletion)
        guard (200..<300).contains((response as? HTTPURLResponse)?.statusCode ?? 0) else {
            throw WeaveMacError.message("无法关闭连接")
        }
    }

    private func request(_ path: String = "", encoded: String? = nil, query: [URLQueryItem] = []) -> URLRequest {
        var components = URLComponents(string: "http://127.0.0.1:\(port)")!
        if let encoded { components.percentEncodedPath = encoded } else { components.path = path }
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
