import Foundation
import WeaveCoreBroker

/// Live readings from the session's own core, over its authenticated loopback controller.
package struct CoreTelemetry: Sendable {
    private static let probeURL = "https://www.gstatic.com/generate_204"
    private let port: UInt16
    private let secret: String
    private let target: String
    private let reader: TrafficReader

    package init(runtime: MacRuntime) {
        port = runtime.controllerPort
        secret = runtime.secret
        target = runtime.target
        reader = runtime.trafficReader
    }

    /// One authenticated stream for this runtime. There is no queue of old
    /// readings. Waiters share the next complete tick, and the first tick
    /// without demand closes the stream. A new session gets a new reader.
    actor TrafficReader {
        private var pending: [CheckedContinuation<CoreTraffic, any Error>] = []
        private var running = false

        func next(_ request: URLRequest) async throws -> CoreTraffic {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { waiter in
                pending.append(waiter)
                if !running {
                    running = true
                    Task { await consume(request) }
                }
            }
        }

        private func consume(_ request: URLRequest) async {
            struct Line: Decodable { let up, down, upTotal, downTotal: Int64 }
            defer {
                running = false
                let waiters = pending
                pending.removeAll()
                for item in waiters { item.resume(throwing: WeaveMacError.message("核心流量读数不可用")) }
            }
            do {
                let (stream, response) = try await CoreTelemetry.streamSession.bytes(for: request)
                defer { stream.task.cancel() }
                guard (response as? HTTPURLResponse)?.statusCode == 200 else { return }
                let decoder = JSONDecoder()
                for try await text in stream.lines {
                    guard !pending.isEmpty else { return }
                    let line = try decoder.decode(Line.self, from: Data(text.utf8))
                    let sample = CoreTraffic(upload: UInt32(clamping: line.up), download: UInt32(clamping: line.down),
                                             totalUpload: UInt64(clamping: line.upTotal), totalDownload: UInt64(clamping: line.downTotal))
                    let waiters = pending
                    pending.removeAll()
                    for item in waiters { item.resume(returning: sample) }
                }
            } catch { return }
        }
    }

    package func traffic() async throws -> CoreTraffic {
        try await reader.next(request("/traffic", timeout: 4))
    }

    /// One small request through the current exit. Zero means it did not get through.
    package func latency() async -> UInt32 { await latency(of: target) }

    /// The same request through any proxy or group of the running configuration.
    package func latency(of proxy: String) async -> UInt32 {
        struct Reply: Decodable { let delay: UInt32 }
        let query = [URLQueryItem(name: "url", value: Self.probeURL), URLQueryItem(name: "timeout", value: "5000")]
        var name = CharacterSet.urlPathAllowed
        name.remove(charactersIn: "/")
        guard let encoded = proxy.addingPercentEncoding(withAllowedCharacters: name),
              let (data, response) = try? await Self.session.data(for: request(encoded: "/proxies/\(encoded)/delay", query: query)),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return 0 }
        return reply.delay
    }

    /// The busiest connections first, cut to what one reply can carry.
    package func connections() async throws -> [CoreConnection] { try await snapshot().connections }

    package typealias Snapshot = (connections: [CoreConnection], upload: UInt64?, download: UInt64?)

    /// The same response carries cumulative totals even after short connections disappear.
    package func snapshot() async throws -> Snapshot {
        let (data, response) = try await Self.session.data(for: request("/connections"))
        guard (response as? HTTPURLResponse)?.statusCode == 200, data.count <= 8 * 1024 * 1024 else {
            throw WeaveMacError.message("核心连接列表不可用")
        }
        return try Self.parseSnapshot(data)
    }

    package static func parseConnections(_ data: Data) throws -> [CoreConnection] {
        try parseSnapshot(data).connections
    }

    package static func parseSnapshot(_ data: Data) throws -> Snapshot {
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
            let uploadTotal, downloadTotal: UInt64?
        }
        let reply = try JSONDecoder().decode(Reply.self, from: data)
        guard let items = reply.connections, !items.isEmpty else { return ([], reply.uploadTotal, reply.downloadTotal) }
        // Order indices, then format at most the 200 entries the UI and broker can show.
        let bytes: [UInt64] = items.map {
            let sum = ($0.upload ?? 0).addingReportingOverflow($0.download ?? 0)
            return sum.overflow ? UInt64.max : sum.partialValue
        }
        let indices = items.indices.sorted { bytes[$0] > bytes[$1] }.prefix(CoreConnection.maxCount)
        let formatter = ISO8601DateFormatter()
        let busiest: [CoreConnection] = indices.map { index in
            let item = items[index]
            let upload: UInt64 = item.upload ?? 0
            let download: UInt64 = item.download ?? 0
            let name: String = item.metadata.host ?? ""
            let host: String = name.isEmpty ? item.metadata.destinationIP ?? "" : name
            // Fractions of a second beyond milliseconds are not accepted by the formatter.
            var started: UInt64 = 0
            if var text = item.start {
                if let dot = text.firstIndex(of: ".") {
                    let zone = text[text.index(after: dot)...].firstIndex { !$0.isNumber } ?? text.endIndex
                    text.removeSubrange(dot..<zone)
                }
                if let date = formatter.date(from: text) { started = UInt64(max(0, date.timeIntervalSince1970)) }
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
            return connection
        }
        return (busiest, reply.uploadTotal, reply.downloadTotal)
    }

    private static func clipped(_ value: String, _ limit: Int) -> String {
        if value.utf8.count <= limit, !value.utf8.contains(0) { return value }
        var result = ""
        var remaining = limit
        for character in value where character != "\0" {
            remaining -= character.utf8.count
            guard remaining >= 0 else { break }
            result.append(character)
        }
        return result
    }

    /// Closes one connection, or all of them.
    package func close(connection id: String?) async throws {
        var deletion = request(id.map { "/connections/\($0)" } ?? "/connections")
        deletion.httpMethod = "DELETE"
        let (_, response) = try await Self.session.data(for: deletion)
        guard (200..<300).contains((response as? HTTPURLResponse)?.statusCode ?? 0) else {
            throw WeaveMacError.message("无法关闭连接")
        }
    }

    private func request(_ path: String = "", encoded: String? = nil, query: [URLQueryItem] = [], timeout: TimeInterval = 7) -> URLRequest {
        var components = URLComponents(string: "http://127.0.0.1:\(port)")!
        if let encoded { components.percentEncodedPath = encoded } else { components.path = path }
        if !query.isEmpty { components.queryItems = query }
        var request = URLRequest(url: components.url!)
        request.timeoutInterval = timeout
        request.setValue("Bearer \(secret)", forHTTPHeaderField: "Authorization")
        return request
    }

    /// One for every reading: a session of its own for each request costs more than the request.
    private static let session = makeSession(timeout: 8)
    private static let streamSession = makeSession(timeout: 180)
    private static func makeSession(timeout: TimeInterval) -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.connectionProxyDictionary = ["HTTPEnable": 0, "HTTPSEnable": 0, "SOCKSEnable": 0]
        configuration.timeoutIntervalForResource = timeout
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        return URLSession(configuration: configuration)
    }
}
