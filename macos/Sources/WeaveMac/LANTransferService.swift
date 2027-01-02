import WeaveCoreRuntime
import Darwin
import Foundation
import Network

final class OneTimeTransferServer: @unchecked Sendable {
    enum End: Sendable {
        case used, expired, stopped, interrupted
    }

    let completion: AsyncStream<End>
    private let completionEvents: AsyncStream<End>.Continuation
    private let packet: Data
    private let token: String
    private let queue = DispatchQueue(label: "io.weave.lan.export")
    // The listener, connections and deadlines all change on the Network callback queue.
    private var listener: NWListener?
    private var starting: CheckedContinuation<UInt16, Error>?
    private var deadline: DispatchWorkItem?
    private var connections: [ObjectIdentifier: NWConnection] = [:]
    private var end: End?
    private var consumed = false

    init(packet: Data, token: String) {
        self.packet = packet
        self.token = token
        (completion, completionEvents) = AsyncStream.makeStream(of: End.self, bufferingPolicy: .bufferingNewest(1))
    }

    var canShare: Bool {
        queue.sync { listener != nil && starting == nil && end == nil && !consumed }
    }

    func start(host: String, expirySeconds: TimeInterval = 300) async throws -> UInt16 {
        guard PrivateIPv4.isAllowed(host) else {
            throw WeaveMacError.message("未找到可用的局域网 IPv4 地址")
        }
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = NWEndpoint.hostPort(
            host: NWEndpoint.Host(host),
            port: .any,
        )
        let listener = try NWListener(using: parameters, on: .any)
        listener.newConnectionLimit = 4
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                queue.async {
                    self.startListener(listener, expirySeconds: expirySeconds, continuation: continuation)
                }
            }
        } onCancel: {
            stop()
        }
    }

    private func startListener(
        _ listener: NWListener,
        expirySeconds: TimeInterval,
        continuation: CheckedContinuation<UInt16, Error>
    ) {
        guard end == nil, self.listener == nil else {
            continuation.resume(throwing: CancellationError())
            return
        }
        self.listener = listener
        starting = continuation
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { connection.cancel(); return }
            self.handle(connection)
        }
        listener.stateUpdateHandler = { [weak self] state in
            guard let self, self.end == nil else { return }
            switch state {
            case .ready:
                guard let starting = self.starting else { return }
                guard let port = self.listener?.port?.rawValue else {
                    self.finish(.interrupted, startupError: WeaveMacError.message("无法获取分享端口"))
                    return
                }
                self.starting = nil
                self.setDeadline(after: expirySeconds, result: .expired)
                starting.resume(returning: port)
            case let .failed(error):
                self.finish(.interrupted, startupError: error)
            case .cancelled:
                self.finish(.interrupted, startupError: WeaveMacError.message("局域网分享连接已中断"))
            default:
                break
            }
        }
        setDeadline(after: 10, result: .interrupted, startupError: WeaveMacError.message("局域网分享启动超时"))
        listener.start(queue: queue)
    }

    private func setDeadline(after seconds: TimeInterval, result: End, startupError: Error? = nil) {
        deadline?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.finish(result, startupError: startupError) }
        deadline = work
        queue.asyncAfter(deadline: .now() + seconds, execute: work)
    }

    func stop() {
        queue.async { self.finish(.stopped) }
    }

    private func finish(_ result: End, startupError: Error? = nil) {
        guard end == nil else { return }
        end = result
        deadline?.cancel()
        deadline = nil
        listener?.stateUpdateHandler = nil
        listener?.newConnectionHandler = nil
        listener?.cancel()
        listener = nil
        for connection in connections.values { connection.cancel() }
        connections.removeAll()
        let pendingStart = starting
        starting = nil
        pendingStart?.resume(throwing: startupError ?? CancellationError())
        completionEvents.yield(result)
        completionEvents.finish()
    }

    private func handle(_ connection: NWConnection) {
        guard end == nil, !consumed else { connection.cancel(); return }
        connections[ObjectIdentifier(connection)] = connection
        connection.start(queue: queue)
        receiveRequest(connection, buffer: Data())
    }

    private func close(_ connection: NWConnection) {
        connections.removeValue(forKey: ObjectIdentifier(connection))
        connection.cancel()
    }

    private func receiveRequest(_ connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 8_192) {
            [weak self] data, _, isComplete, error in
            guard let self else { connection.cancel(); return }
            guard self.end == nil else { return }
            if error != nil {
                self.close(connection)
                return
            }
            var requestData = buffer
            if let data { requestData.append(data) }
            guard requestData.count <= 8_192 else { self.close(connection); return }
            guard requestData.range(of: Data("\r\n\r\n".utf8)) != nil else {
                if isComplete {
                    self.close(connection)
                    return
                }
                self.receiveRequest(connection, buffer: requestData)
                return
            }
            let request = String(data: requestData, encoding: .utf8) ?? ""
            let requestLine = request.components(separatedBy: "\r\n").first ?? ""
            let expected = Set([
                "GET /v1/\(self.token) HTTP/1.0",
                "GET /v1/\(self.token) HTTP/1.1",
            ])
            let allowed = !self.consumed && expected.contains(requestLine)

            if allowed {
                self.consumed = true
                let header = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/vnd.weave.transfer\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Content-Length: \(self.packet.count)\r\n"
                    + "Connection: close\r\n\r\n"
                connection.send(content: Data(header.utf8) + self.packet, completion: .contentProcessed { [weak self] error in
                    guard let self else { connection.cancel(); return }
                    self.finish(error == nil ? .used : .interrupted)
                })
            } else {
                let body = Data("Not Found".utf8)
                let response = Data(
                    "HTTP/1.1 404 Not Found\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n".utf8
                ) + body
                connection.send(content: response, completion: .contentProcessed { [weak self] _ in
                    guard let self else { connection.cancel(); return }
                    self.close(connection)
                })
            }
        }
    }
}

enum LANTransferClient {
    static func fetch(_ link: TransferLink, timeout: DispatchTimeInterval = .seconds(90)) async throws -> Data {
        guard let port = NWEndpoint.Port(rawValue: link.port) else {
            throw WeaveMacError.message("传输端口无效")
        }
        let connection = NWConnection(host: NWEndpoint.Host(link.host), port: port, using: .tcp)
        let request = Data("GET /v1/\(link.token) HTTP/1.1\r\nHost: \(link.host)\r\nConnection: close\r\n\r\n".utf8)
        return try await LANTransferFetch(connection: connection).run(request: request, timeout: timeout)
    }
}

/// Network callbacks, cancellation and the deadline all complete on the connection's queue.
private final class LANTransferFetch: @unchecked Sendable {
    private let connection: NWConnection
    private let queue = DispatchQueue(label: "io.weave.lan.import")
    private var data = Data()
    private var continuation: CheckedContinuation<Data, Error>?
    private var deadline: DispatchWorkItem?
    private var cancelled = false

    init(connection: NWConnection) {
        self.connection = connection
    }

    func run(request: Data, timeout: DispatchTimeInterval) async throws -> Data {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                queue.async { self.start(request: request, timeout: timeout, continuation: continuation) }
            }
        } onCancel: {
            queue.async {
                self.cancelled = true
                self.complete(.failure(CancellationError()))
            }
        }
    }

    private func start(request: Data, timeout: DispatchTimeInterval, continuation: CheckedContinuation<Data, Error>) {
        guard !cancelled else {
            continuation.resume(throwing: CancellationError())
            return
        }
        self.continuation = continuation
        let deadline = DispatchWorkItem { [weak self] in
            self?.complete(.failure(WeaveMacError.message("局域网导入超时，请确认发送端仍在分享后重试")))
        }
        self.deadline = deadline
        queue.asyncAfter(deadline: .now() + timeout, execute: deadline)
        connection.stateUpdateHandler = { [weak self] state in
            guard let self, self.continuation != nil else { return }
            switch state {
            case .ready:
                self.connection.send(content: request, completion: .contentProcessed { [weak self] error in
                    guard let self, self.continuation != nil else { return }
                    if let error { self.complete(.failure(error)) }
                    else { self.receive() }
                })
            case let .failed(error):
                self.complete(.failure(error))
            case .cancelled:
                self.complete(.failure(CancellationError()))
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) {
            [weak self] bytes, _, isComplete, error in
            guard let self, self.continuation != nil else { return }
            if let error {
                self.complete(.failure(error))
                return
            }
            if let bytes {
                guard self.data.count + bytes.count <= TransferLimits.maxCiphertextBytes + 4_096 else {
                    self.complete(.failure(WeaveMacError.message("传输内容超过限制")))
                    return
                }
                self.data.append(bytes)
            }
            if isComplete { self.finishResponse() }
            else { self.receive() }
        }
    }

    private func finishResponse() {
        guard
            let separator = data.range(of: Data("\r\n\r\n".utf8)),
            let statusEnd = data.range(of: Data("\r\n".utf8)),
            let status = String(data: data[..<statusEnd.lowerBound], encoding: .utf8),
            status.hasPrefix("HTTP/1.1 200 ")
        else {
            complete(.failure(WeaveMacError.message("发送设备拒绝了传输或链接已失效")))
            return
        }
        let header = String(data: data[..<separator.lowerBound], encoding: .utf8) ?? ""
        // A header may come twice; that must not stop the app.
        let fields = Dictionary(header
            .components(separatedBy: "\r\n")
            .dropFirst()
            .compactMap { line -> (String, String)? in
                let parts = line.split(separator: ":", maxSplits: 1).map(String.init)
                guard parts.count == 2 else { return nil }
                return (parts[0].trimmingCharacters(in: .whitespaces).lowercased(), parts[1].trimmingCharacters(in: .whitespaces))
            }, uniquingKeysWith: { first, _ in first })
        guard fields["content-type"]?.lowercased() == "application/vnd.weave.transfer",
              let declared = fields["content-length"].flatMap(Int.init),
              declared > 0,
              declared <= TransferLimits.maxCiphertextBytes,
              data.count - separator.upperBound == declared
        else {
            complete(.failure(WeaveMacError.message("发送设备返回了无效传输响应")))
            return
        }
        let body = data[separator.upperBound...]
        complete(.success(Data(body)))
    }

    private func complete(_ result: Result<Data, Error>) {
        guard let continuation else { return }
        self.continuation = nil
        deadline?.cancel()
        deadline = nil
        connection.stateUpdateHandler = nil
        connection.cancel()
        continuation.resume(with: result)
    }
}

enum LocalAddress {
    static func privateIPv4() -> String? {
        var pointer: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&pointer) == 0, let first = pointer else { return nil }
        defer { freeifaddrs(pointer) }
        var candidates: [(name: String, address: String)] = []
        for interface in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let flags = Int32(interface.pointee.ifa_flags)
            guard
                flags & IFF_UP != 0,
                flags & IFF_LOOPBACK == 0,
                flags & IFF_POINTOPOINT == 0
            else { continue }
            let address = interface.pointee.ifa_addr
            guard address?.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            let result = getnameinfo(
                address,
                socklen_t(address!.pointee.sa_len),
                &host,
                socklen_t(host.count),
                nil,
                0,
                NI_NUMERICHOST
            )
            guard result == 0 else { continue }
            let value = String(decoding: host.prefix { $0 != 0 }.map(UInt8.init), as: UTF8.self)
            guard PrivateIPv4.isAllowed(value), !value.hasPrefix("127.") else { continue }
            let rawName = interface.pointee.ifa_name!
            let name = String(cString: rawName)
            guard !name.hasPrefix("utun"),
                  !name.hasPrefix("awdl"),
                  !name.hasPrefix("llw"),
                  !name.hasPrefix("gif"),
                  !name.hasPrefix("stf") else { continue }
            candidates.append((name, value))
        }
        return candidates.sorted {
            interfacePriority($0.name) < interfacePriority($1.name)
        }.first?.address
    }

    private static func interfacePriority(_ name: String) -> Int {
        if name == "en0" { return 0 }
        if name.hasPrefix("en") { return 1 }
        if name.hasPrefix("bridge") { return 2 }
        return 3
    }
}
