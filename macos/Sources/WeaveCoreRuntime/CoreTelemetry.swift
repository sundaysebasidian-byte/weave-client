import Foundation
import WeaveCoreBroker

/// Live readings from the session's own core, over its authenticated loopback controller.
package struct CoreTelemetry: Sendable {
    static let probeURL = "https://www.gstatic.com/generate_204"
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
    package func latency(of proxy: String) async -> UInt32 { await latency(of: proxy, url: Self.probeURL, timeout: 5000) }

    /// Measured apart from the core's own health check, whose state decides what its groups use.
    package func sample(_ proxy: String) async -> UInt32 { await latency(of: proxy, url: Self.probeURL + "?q=1", timeout: 3000) }

    private func latency(of proxy: String, url: String, timeout: Int) async -> UInt32 {
        struct Reply: Decodable { let delay: UInt32 }
        let query = [URLQueryItem(name: "url", value: url), URLQueryItem(name: "timeout", value: String(timeout))]
        guard let encoded = try? Self.escaped(proxy),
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
            /// Decode and validate every item, but retain only the same stable
            /// top-K winners as the original full-array sort. This bounds native
            /// Swift connection objects even when the core returns thousands.
            struct Busiest: Decodable {
                struct Ranked {
                    let value: Connection
                    let bytes: UInt64
                    let position: Int

                    /// Total order: old stable sort kept incoming order for ties.
                    func better(than other: Ranked) -> Bool {
                        bytes > other.bytes || (bytes == other.bytes && position < other.position)
                    }
                }
                let entries: [Ranked]
                init(from decoder: any Decoder) throws {
                    var items = try decoder.unkeyedContainer()
                    var heap: [Ranked] = []
                    let limit = CoreConnection.maxCount
                    heap.reserveCapacity(limit)
                    var position = 0
                    while !items.isAtEnd {
                        // Do not skip invalid lower-ranked entries. Their decode
                        // must still fail just as it did in the full-array parser.
                        let item = try items.decode(Connection.self)
                        let sum = (item.upload ?? 0).addingReportingOverflow(item.download ?? 0)
                        let next = Ranked(value: item, bytes: sum.overflow ? UInt64.max : sum.partialValue, position: position)
                        position += 1
                        if heap.count < limit {
                            heap.append(next)
                            var child = heap.count - 1
                            while child > 0 {
                                let parent = (child - 1) / 2
                                guard heap[parent].better(than: heap[child]) else { break }
                                heap.swapAt(parent, child)
                                child = parent
                            }
                        } else if let worst = heap.first, next.better(than: worst) {
                            heap[0] = next
                            var parent = 0
                            while parent * 2 + 1 < heap.count {
                                let left = parent * 2 + 1
                                let right = left + 1
                                let worse = right < heap.count && heap[left].better(than: heap[right]) ? right : left
                                guard heap[parent].better(than: heap[worse]) else { break }
                                heap.swapAt(parent, worse)
                                parent = worse
                            }
                        }
                    }
                    entries = heap.sorted { $0.better(than: $1) }
                }
            }
            let connections: Busiest?
            let uploadTotal, downloadTotal: UInt64?
        }
        let reply = try JSONDecoder().decode(Reply.self, from: data)
        guard let entries = reply.connections?.entries, !entries.isEmpty else {
            return ([], reply.uploadTotal, reply.downloadTotal)
        }
        let formatter = ISO8601DateFormatter()
        let busiest: [CoreConnection] = entries.map { ranked in
            let item = ranked.value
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

    /// Replaces the running configuration. The core answers 400 and keeps the old one when it
    /// cannot read the new one.
    package func apply(configuration: String) async throws {
        var replacement = request("/configs", query: [URLQueryItem(name: "force", value: "true")], timeout: 15)
        replacement.httpMethod = "PUT"
        replacement.httpBody = try JSONSerialization.data(withJSONObject: ["payload": configuration])
        replacement.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let (_, response) = try await Self.streamSession.data(for: replacement)
        guard (response as? HTTPURLResponse)?.statusCode == 204 else { throw WeaveMacError.message("核心没有接受新的设置，当前连接保持不变") }
    }

    /// Fixes which member a group uses for as long as it answers.
    package func select(_ proxy: String, in group: String) async throws {
        var change = request(encoded: "/proxies/\(try Self.escaped(group))")
        change.httpMethod = "PUT"
        change.httpBody = try JSONSerialization.data(withJSONObject: ["name": proxy])
        change.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let (_, response) = try await Self.session.data(for: change)
        guard (response as? HTTPURLResponse)?.statusCode == 204 else { throw WeaveMacError.message("核心没有接受新的设置，当前连接保持不变") }
    }

    /// The last delay the core itself measured through each proxy; zero is no answer.
    package func lastDelays() async throws -> [String: UInt32] {
        struct Reply: Decodable {
            struct Proxy: Decodable {
                struct Reading: Decodable { let delay: UInt32 }
                struct State: Decodable { let history: [Reading]? }
                let extra: [String: State]?
            }
            let proxies: [String: Proxy]
        }
        let (data, response) = try await Self.session.data(for: request("/proxies"))
        guard (response as? HTTPURLResponse)?.statusCode == 200, data.count <= 32 * 1024 * 1024 else {
            throw WeaveMacError.message("核心流量读数不可用")
        }
        return try JSONDecoder().decode(Reply.self, from: data).proxies
            .compactMapValues { $0.extra?[Self.probeURL]?.history?.last?.delay }
    }

    private static func escaped(_ name: String) throws -> String {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/")
        guard let value = name.addingPercentEncoding(withAllowedCharacters: allowed) else { throw WeaveMacError.message("核心流量读数不可用") }
        return value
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
