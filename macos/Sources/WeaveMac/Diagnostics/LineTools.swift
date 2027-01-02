import Darwin
import Foundation
import Security
import WeaveCoreRuntime
import WeaveImport

/// Speed, line, NAT, certificate and route checks. Each runs only when asked and keeps nothing.
enum LineTools {
    static let speedDownURL = "https://speed.cloudflare.com/__down"
    static let speedUpURL = "https://speed.cloudflare.com/__up"
    static let lineURL = "https://www.gstatic.com/generate_204"
    static let stunServers = [("stun.cloudflare.com", "3478"), ("stun.l.google.com", "19302")]

    private static func session(_ timeout: TimeInterval = 15, delegate: URLSessionDelegate? = nil) -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = timeout
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        // URLSession follows the system proxy, so these measure what other apps get.
        return URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
    }

    // MARK: Speed

    /// Megabits per second over a few parallel streams, reporting as it goes.
    static func speed(upload: Bool, seconds: Double = 8, progress: @escaping @MainActor (Double) -> Void) async throws -> Double {
        let session = session()
        defer { session.invalidateAndCancel() }
        let started = Date()
        let size = upload ? 2 << 20 : 10 << 20
        let body = upload ? Data(count: size) : Data()
        var total = 0
        try await withThrowingTaskGroup(of: Int.self) { group in
            func request() {
                group.addTask {
                    if upload {
                        var request = URLRequest(url: URL(string: speedUpURL)!)
                        request.httpMethod = "POST"
                        let (_, response) = try await session.upload(for: request, from: body)
                        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw failed }
                    } else {
                        // To a file: four of these held in memory would be forty megabytes.
                        let (file, response) = try await session.download(from: URL(string: "\(speedDownURL)?bytes=\(size)")!)
                        defer { try? FileManager.default.removeItem(at: file) }
                        let received = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize
                        guard (response as? HTTPURLResponse)?.statusCode == 200, received == size else { throw failed }
                    }
                    return size
                }
            }
            for _ in 0..<4 { request() }
            while let bytes = try await group.next() {
                total += bytes
                let elapsed = Date().timeIntervalSince(started)
                await progress(Double(total) * 8 / max(elapsed, 0.001) / 1_000_000)
                // A bounded amount of data, however fast the line is.
                if elapsed >= seconds || total >= 200 << 20 {
                    group.cancelAll()
                    break
                }
                request()
            }
        }
        return Double(total) * 8 / max(Date().timeIntervalSince(started), 0.001) / 1_000_000
    }

    private static var failed: WeaveMacError { .message("测速服务没有正常响应") }

    // MARK: Line quality

    static func line(samples: Int = 20, progress: @escaping @MainActor (LatencySummary) -> Void) async -> LatencySummary {
        let session = session(5)
        defer { session.invalidateAndCancel() }
        var values: [Int?] = []
        for _ in 0..<samples {
            if Task.isCancelled { break }
            var request = URLRequest(url: URL(string: lineURL)!)
            request.httpMethod = "HEAD"
            let started = Date()
            let answered = (try? await session.data(for: request)) != nil
            values.append(answered ? Int(Date().timeIntervalSince(started) * 1000) : nil)
            await progress(LatencySummary(values))
            try? await Task.sleep(for: .milliseconds(150))
        }
        return LatencySummary(values)
    }

    // MARK: NAT

    enum NATResult: Equatable, Sendable {
        /// The same outside address for every server: peer to peer connections can usually be made.
        case independent(String)
        /// A different mapping per server: peer to peer connections usually fail.
        case dependent(String, String)
        case single(String)
        case blocked
    }

    static func nat() async -> NATResult {
        await Task.detached(priority: .userInitiated) { natBlocking() }.value
    }

    private static func natBlocking() -> NATResult {
        let socket = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        guard socket >= 0 else { return .blocked }
        defer { close(socket) }
        var timeout = timeval(tv_sec: 2, tv_usec: 0)
        setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        var seen: [String] = []
        // One socket, so a difference comes from the server asked and not from a new local port.
        for (host, port) in stunServers {
            var hints = addrinfo()
            hints.ai_family = AF_INET
            hints.ai_socktype = SOCK_DGRAM
            var info: UnsafeMutablePointer<addrinfo>?
            guard getaddrinfo(host, port, &hints, &info) == 0, let info else { continue }
            defer { freeaddrinfo(info) }
            let id = (0..<12).map { _ in UInt8.random(in: 0...255) }
            let request = STUN.request(id)
            for _ in 0..<2 {
                guard sendto(socket, request, request.count, 0, info.pointee.ai_addr, info.pointee.ai_addrlen) == request.count else { break }
                var buffer = [UInt8](repeating: 0, count: 1500)
                let count = recv(socket, &buffer, buffer.count, 0)
                if count > 0, let address = STUN.mappedAddress(Array(buffer[0..<count]), id: id) {
                    seen.append(address)
                    break
                }
            }
        }
        guard let first = seen.first else { return .blocked }
        guard seen.count > 1 else { return .single(first) }
        return seen[1] == first ? .independent(first) : .dependent(first, seen[1])
    }

    // MARK: Certificate

    struct Certificate: Equatable, Sendable {
        var protocolName = ""
        var subject = ""
        var issuer = ""
        var expires: Date?
        var trusted = false
    }

    static func certificate(host: String) async throws -> Certificate {
        let name = try checkedHost(host)
        guard let url = URL(string: "https://\(name.contains(":") ? "[\(name)]" : name)/") else {
            throw WeaveMacError.message("请输入域名或 IP")
        }
        let collector = CertificateCollector()
        let session = session(10, delegate: collector)
        defer { session.finishTasksAndInvalidate() }
        var request = URLRequest(url: url)
        request.httpMethod = "HEAD"
        do { _ = try await session.data(for: request) }
        catch { if collector.result.subject.isEmpty { throw error } }
        return collector.result
    }

    private final class CertificateCollector: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        private let lock = NSLock()
        private var value = Certificate()
        var result: Certificate { lock.withLock { value } }

        func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            if let trust = challenge.protectionSpace.serverTrust,
               let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first {
                let trusted = SecTrustEvaluateWithError(trust, nil)
                let subject = SecCertificateCopySubjectSummary(leaf) as String? ?? ""
                let issuer = chain.count > 1 ? SecCertificateCopySubjectSummary(chain[1]) as String? ?? "" : subject
                let values = SecCertificateCopyValues(leaf, [kSecOIDX509V1ValidityNotAfter] as CFArray, nil) as? [CFString: Any]
                let expiry = (values?[kSecOIDX509V1ValidityNotAfter] as? [CFString: Any])?[kSecPropertyKeyValue] as? Double
                lock.withLock {
                    value.subject = subject
                    value.issuer = issuer
                    value.trusted = trusted
                    value.expires = expiry.map { Date(timeIntervalSinceReferenceDate: $0) }
                }
            }
            // Default handling still refuses an untrusted certificate; only the details are recorded.
            completionHandler(.performDefaultHandling, nil)
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, didFinishCollecting metrics: URLSessionTaskMetrics) {
            guard let version = metrics.transactionMetrics.last?.negotiatedTLSProtocolVersion else { return }
            lock.withLock {
                value.protocolName = version == .TLSv13 ? "TLS 1.3" : version == .TLSv12 ? "TLS 1.2" : "TLS"
            }
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    // MARK: Route

    /// Only names and addresses reach the command line, never anything that could read as an option.
    static func checkedHost(_ text: String) throws -> String {
        let host = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard RouteExplanation.bytes(host) != nil || RuleSets.validDomain(host, prefixes: false) else {
            throw WeaveMacError.message("请输入域名或 IP")
        }
        return host
    }

    /// Each hop as traceroute prints it, delivered line by line.
    static func trace(host: String, line: @escaping @MainActor (String) -> Void) async throws {
        let name = try checkedHost(host)
        let process = Process()
        let v6 = name.contains(":")
        process.executableURL = URL(fileURLWithPath: v6 ? "/usr/sbin/traceroute6" : "/usr/sbin/traceroute")
        process.arguments = ["-n", "-q", "1", "-w", "2", "-m", "20", name]
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = FileHandle.nullDevice
        try process.run()
        var answered = false
        try await withTaskCancellationHandler {
            for try await text in pipe.fileHandleForReading.bytes.lines {
                answered = true
                await line(text)
            }
        } onCancel: {
            process.terminate()
        }
        if process.isRunning { process.terminate() }
        // It explains itself on the error stream only, which would leave the page without a word.
        if !answered, !Task.isCancelled { throw WeaveMacError.message("没有得到路由结果，请检查地址后重试") }
    }
}
