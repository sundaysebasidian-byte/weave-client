import WeaveCoreRuntime
import CWeaveHTTP
import Darwin
import Foundation
import Testing
@testable import WeaveMac

@Suite("HTTPS transport and destination policy", .serialized) @MainActor
struct SubscriptionFetchTests {
    @Test func cancelledFetchDoesNotWaitForNetworkTimeout() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let operation = try fixture.operation()
        let url = fixture.url("hang")
        // Measure actual transport completion, not when the shared MainActor later
        // resumes this test. Require the real local HTTPS request before cancelling.
        let task = Task.detached {
            do {
                _ = try await operation.fetch(url)
                return (false, ContinuousClock.now)
            } catch {
                return (error is CancellationError, ContinuousClock.now)
            }
        }
        defer { task.cancel() }
        let deadline = ContinuousClock.now.advanced(by: .seconds(10))
        var receivedRequest = false
        while ContinuousClock.now < deadline {
            if (try? fixture.events().contains(where: { $0["event"] == "request" && $0["path"] == "/hang" })) == true {
                receivedRequest = true
                break
            }
            try await Task.sleep(for: .milliseconds(20))
        }
        try #require(receivedRequest)
        let cancelled = ContinuousClock.now
        task.cancel()
        let (wasCancelled, finished) = await task.value
        #expect(wasCancelled)
        #expect(finished >= cancelled)
        #expect(cancelled.duration(to: finished) < .seconds(3))
    }

    @Test func alreadyCancelledFetchDoesNotOpenSocket() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let operation = try fixture.operation()
        // Cancellation precedes fetch invocation, rather than racing task scheduling.
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await operation.fetch(fixture.url("hang"))
        }
        await #expect(throws: CancellationError.self) { try await task.value }
        #expect(try fixture.events().isEmpty)
    }

    @Test func cancellationDuringCoreResolutionNeverStartsHTTPS() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let operation = try fixture.operation(hostResolver: { _ in
            do { try await Task.sleep(for: .seconds(30)) }
            catch { throw WeaveMacError.message("DNS query cancelled") }
            return ["8.8.8.8"]
        })
        let task = Task { try await operation.fetch(fixture.url("success")) }
        try await Task.sleep(for: .milliseconds(20))
        task.cancel()
        await #expect(throws: CancellationError.self) { try await task.value }
        #expect(try fixture.events().isEmpty)
    }

    @Test(arguments: ["too-large", "gzip-bomb", "huge-headers", "invalid-utf8", "server-error"])
    func invalidResponsesAreRejected(path: String) async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        await #expect(throws: (any Error).self) { try await fixture.operation().fetch(fixture.url(path)) }
    }

    @Test(arguments: ["success", "chunked", "redirect"])
    func TLSHostAndPayloadRemainCorrect(path: String) async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let operation = try fixture.operation()
        let response = try await operation.fetch(fixture.url(path))
        #expect(response.payload == "proxies: []")
        #expect(response.url.host == HTTPSFixture.hostname)
        let events = try fixture.events()
        #expect(events.contains { $0["event"] == "sni" && $0["name"] == HTTPSFixture.hostname })
        #expect(events.contains { $0["event"] == "request" && $0["host"] == "\(HTTPSFixture.hostname):\(fixture.port)" })
        await #expect(throws: (any Error).self) { try await operation.fetch(fixture.url("success")) }
    }

    @Test(arguments: [false, true]) func badCertificateOrHostnameIsRejected(wrongHost: Bool) async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let host = wrongHost ? "wrong.fixture.invalid" : HTTPSFixture.hostname
        do {
            _ = try await fixture.operation(trustFixture: wrongHost, host: host).fetch(fixture.url("success", host: host))
            Issue.record("Invalid TLS identity was accepted")
        } catch { #expect(error.localizedDescription.contains("证书")) }
        #expect(try !fixture.events().contains { $0["event"] == "request" })
    }

    @Test func actualResolvedPrivateAddressIsBlockedBeforeConnect() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        // URL has a public-style hostname; libcurl resolves it to loopback via the test DNS entry.
        // Production's actual socket callback must refuse before the listener accepts a socket.
        do {
            _ = try await fixture.operation(allowFixtureLoopback: false).fetch(fixture.url("success"))
            Issue.record("A private connection escaped the production address filter")
        } catch { #expect(error.localizedDescription.contains("内网")) }
        #expect(try fixture.events().isEmpty)
    }

    @Test func suppliedCoreAddressIsPinnedAndPrivateResultsAreRejected() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        // The injected test DNS entry normally points at the successful loopback TLS fixture.
        // A supplied public answer must replace it. The fixture-only socket filter then refuses
        // that public address, proving it was used without sending traffic outside the machine.
        for address in ["8.8.8.8", "127.0.0.1", "invalid,127.0.0.1"] {
            await #expect(throws: (any Error).self) {
                try await fixture.operation(hostResolver: { _ in [address] }).fetch(fixture.url("success"))
            }
        }
        #expect(try fixture.events().isEmpty)
    }

    @Test func actualCoreDNSReturnsRealAddressesInFakeIPMode() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveCoreDNS-\(UUID())")
        defer { try? FileManager.default.removeItem(at: root) }
        let selected = MacSubscription(id: UUID(), name: "DNS fixture", source: "file://fixture",
                                       payload: "proxies: [{name: Fixture, type: socks5, server: 127.0.0.1, port: 9}]",
                                       nodeCount: 1, updatedAt: .distantPast)
        let runtime = try CoreRuntime.prepare(provider: selected.payload, selectedNodeName: "Fixture", enableTun: false, root: root)
        defer { _ = try? runtime.directory.removeAfterCoreExit() }
        let config = runtime.directory.url.appendingPathComponent("config.yaml")
        var yaml = try String(contentsOf: config, encoding: .utf8)
        let start = try #require(yaml.range(of: "  default-nameserver:"))
        let end = try #require(yaml.range(of: "sniffer:"))
        let upstream = "'127.0.0.1:\(try fixture.dnsPort())'"
        yaml.replaceSubrange(start.lowerBound..<end.lowerBound,
                             with: "  default-nameserver: [\(upstream)]\n  nameserver: [\(upstream)]\n  proxy-server-nameserver: [\(upstream)]\n")
        try yaml.write(to: config, atomically: true, encoding: .utf8)
        let core = Process()
        core.executableURL = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("Resources/mihomo")
        core.arguments = ["-d", runtime.directory.url.path, "-f", config.path]
        core.standardInput = runtime.directory.lease
        core.standardOutput = FileHandle.nullDevice
        core.standardError = FileHandle.nullDevice
        try core.run()
        defer { if core.isRunning { core.terminate(); core.waitForExit() } }
        try await CoreRuntime.waitUntilReady(runtime: runtime, pid: core.processIdentifier, requireTun: false)
        let resolver = CoreDNSResolver(controllerPort: runtime.controllerPort, secret: runtime.secret, processID: core.processIdentifier)
        #expect(try Set(await resolver.resolve("resolved.fixture.invalid")) == ["8.8.8.8", "2606:4700:4700::1111"])
        let unauthorized = CoreDNSResolver(controllerPort: runtime.controllerPort, secret: "wrong", processID: core.processIdentifier)
        await #expect(throws: (any Error).self) { try await unauthorized.resolve("resolved.fixture.invalid") }
        core.terminate()
        core.waitForExit()
        await #expect(throws: (any Error).self) { try await resolver.resolve("resolved.fixture.invalid") }
    }

    @Test(arguments: ["private", "downgrade", "credentials", "loop"])
    func redirectsCannotBypassURLPolicyOrLimit(path: String) async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        do {
            let route = "http://127.0.0.1:\(try fixture.proxyPort())"
            _ = try await fixture.operation(proxy: { _ in route }).fetch(fixture.url(path))
            Issue.record("Unsafe redirect was accepted")
        } catch { #expect(!error.localizedDescription.contains("private-token")) }
        let requests = try fixture.events().filter { $0["event"] == "request" }
        #expect(requests.count == (path == "loop" ? 6 : 1))
        #expect(try !fixture.events().contains { $0["event"] == "proxy" })
    }

    @Test func rejectedAddressAndFailedResolutionNeverUseTheSystemProxy() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let route = "http://127.0.0.1:\(try fixture.proxyPort())"
        let answers: [SubscriptionHostResolver?] = [
            nil, { _ in throw URLError(.timedOut) }, { _ in [] }, { _ in ["127.0.0.1"] },
            { _ in ["198.18.0.1"] }, { _ in ["10.0.0.1", "8.8.8.8"] }, { _ in ["::1"] },
            { _ in ["8.8.8.8\u{0}x"] }
        ]
        for answer in answers {
            let operation = try fixture.operation(allowFixtureLoopback: false, hostResolver: answer, proxy: { _ in route })
            await #expect(throws: (any Error).self) { try await operation.fetch(fixture.url("success")) }
        }
        #expect(try fixture.events().isEmpty)
    }

    @Test func deniedRemoteCollectionCannotReplaceACompleteSubscription() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let content = """
        proxies:
        - {name: local, type: http, server: example.invalid, port: 443}
        proxy-providers:
          remote:
            type: http
            url: '\(fixture.url("success").absoluteString)'
        """
        let fetched = FetchedSubscription(text: content, source: fixture.url("parent").absoluteString, suggestedName: "Example")
        let answer: SubscriptionHostResolver = { _ in ["198.18.0.1"] }
        await #expect(throws: (any Error).self) {
            try await DirectSubscriptionImporter.read(fetched, account: nil, core: nil, complete: true, hostResolver: answer)
        }
        let partial = try await DirectSubscriptionImporter.read(fetched, account: nil, core: nil, complete: false, hostResolver: answer)
        #expect(partial.missing == ["remote"])
        #expect(try fixture.events().isEmpty)
    }

    @Test(arguments: [false, true]) func theSystemProxyCarriesWhatCannotBeReachedDirectly(trusted: Bool) async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let route = "http://127.0.0.1:\(try fixture.proxyPort())"
        // An intentionally bound, non-listening loopback port. The isolated
        // fixture-only filter approves this peer. Production never would.
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw URLError(.cannotConnectToHost) }
        defer { Darwin.close(fd) }
        var endpoint = sockaddr_in()
        endpoint.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        endpoint.sin_family = sa_family_t(AF_INET)
        endpoint.sin_addr.s_addr = inet_addr("127.0.0.1")
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let bound = withUnsafeMutablePointer(to: &endpoint) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, length) == 0 && getsockname(fd, $0, &length) == 0
            }
        }
        guard bound else { throw URLError(.cannotConnectToHost) }
        let port = Int(UInt16(bigEndian: endpoint.sin_port))
        let path = trusted ? "redirect" : "success"
        let target = try #require(URL(string: "https://\(HTTPSFixture.hostname):\(port)/\(path)"))
        let operation = try fixture.operation(trustFixture: trusted, mappedPort: port,
            headers: ["X-Token": ["one"], "Host": ["other"]], proxy: { _ in route })
        if trusted {
            let response = try await operation.fetch(target)
            #expect(response.payload == "proxies: []")
            #expect(response.usage == nil)
        } else {
            await #expect(throws: WeaveMacError.self) { try await operation.fetch(target) }
        }
        let events = try fixture.events()
        let tunnels = events.filter { $0["event"] == "proxy" }
        #expect(tunnels.count == (trusted ? 2 : 1))
        #expect(tunnels.allSatisfy { $0["line"]?.hasPrefix("CONNECT 127.0.0.1:\(port) ") == true })
        let requests = events.filter { $0["event"] == "request" }
        #expect(requests.count == (trusted ? 2 : 0))
        #expect(requests.allSatisfy { $0["token"] == "one" && $0["host"]?.hasPrefix(HTTPSFixture.hostname) == true })
        #expect(events.filter { $0["event"] == "sni" }.allSatisfy { $0["name"] == HTTPSFixture.hostname })
    }

    @Test func aReachableServerIsNotSentThroughTheProxy() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        let route = "http://127.0.0.1:\(try fixture.proxyPort())"
        await #expect(throws: WeaveMacError.self) { try await fixture.operation(proxy: { _ in route }).fetch(fixture.url("server-error")) }
        #expect(try !fixture.events().contains { $0["event"] == "proxy" })
    }

    @Test func serversSeeThePinnedCoresOwnClient() async throws {
        let fixture = try HTTPSFixture()
        defer { fixture.close() }
        _ = try await fixture.operation().fetch(fixture.url("success"))
        let lock = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("core-lock.properties")
        let line = try #require(String(contentsOf: lock, encoding: .utf8).split(separator: "\n").first { $0.hasPrefix("cmfa.version=") })
        let agent = "ClashMetaForAndroid/\(line.dropFirst("cmfa.version=".count)).Meta"
        #expect(try fixture.events().contains { $0["event"] == "request" && $0["agent"] == agent })
    }

    @Test func systemProxySettingsBecomeAddresses() {
        func entry(_ type: CFString, _ host: String, _ port: Int) -> [String: Any] {
            [kCFProxyTypeKey as String: type, kCFProxyHostNameKey as String: host, kCFProxyPortNumberKey as String: port]
        }
        #expect(SystemProxyRoute.address(entry(kCFProxyTypeHTTPS, "127.0.0.1", 7897)) == "http://127.0.0.1:7897")
        #expect(SystemProxyRoute.address(entry(kCFProxyTypeSOCKS, "::1", 7891)) == "socks5://[::1]:7891")
        #expect(SystemProxyRoute.address([kCFProxyTypeKey as String: kCFProxyTypeNone]) == nil)
        #expect(SystemProxyRoute.address(entry(kCFProxyTypeHTTPS, "127.0.0.1", 0)) == nil)
    }

    @Test func sharedAddressPolicyMatchesEveryPlatformFixture() throws {
        let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("tests/fixtures/network/public-addresses.tsv")
        for line in try String(contentsOf: fixture, encoding: .utf8).split(separator: "\n") where !line.hasPrefix("#") {
            let fields = line.split(separator: "\t")
            #expect(fields.count == 2)
            let literal = String(fields[0])
            #expect(literal.withCString { weave_http_is_public_ip($0) } == (fields[1] == "true"), Comment(rawValue: literal))
        }
    }

}

@MainActor private final class HTTPSFixture {
    static let hostname = "https.fixture.invalid"
    private let directory: URL
    private let fixture: URL
    private let process = Process()
    let port: Int

    init() throws {
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("WeaveHTTPS-\(UUID())")
        fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("tests/fixtures/https")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = [fixture.appendingPathComponent("server.py").path, directory.path]
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try process.run()
        let portFile = directory.appendingPathComponent("port.txt")
        var found: Int?
        for _ in 0..<500 {
            if let value = try? String(contentsOf: portFile, encoding: .utf8), let port = Int(value), port > 0 { found = port; break }
            if !process.isRunning { break }
            Thread.sleep(forTimeInterval: 0.01)
        }
        guard let found else {
            if process.isRunning { process.terminate() }
            throw WeaveMacError.message("Isolated HTTPS fixture did not start")
        }
        port = found
    }

    func url(_ path: String, host: String = hostname) -> URL { URL(string: "https://\(host):\(port)/\(path)")! }

    func operation(trustFixture: Bool = true, allowFixtureLoopback: Bool = true, host: String = hostname, mappedPort: Int? = nil,
                   headers: [String: [String]] = [:], hostResolver: SubscriptionHostResolver? = nil,
                   proxy: (@Sendable (URL) -> String?)? = nil) throws -> SubscriptionFetchOperation {
        try fixture.appendingPathComponent("test-only-cert.pem").path.withCString { ca in
            try "\(host):\(mappedPort ?? port):127.0.0.1".withCString { resolve in
                let options = WeaveHTTPOptions(certificate_authority_file: trustFixture ? ca : nil, resolve_entry: resolve,
                                               address_filter: allowFixtureLoopback ? fixtureLoopback : nil, user_agent: nil)
                return try SubscriptionFetchOperation(options: options, headers: headers, hostResolver: hostResolver, proxy: proxy)
            }
        }
    }

    func dnsPort() throws -> Int { try Int(String(contentsOf: directory.appendingPathComponent("dns-port.txt"), encoding: .utf8))! }

    func proxyPort() throws -> Int { try Int(String(contentsOf: directory.appendingPathComponent("proxy-port.txt"), encoding: .utf8))! }

    func events() throws -> [[String: String]] {
        let path = directory.appendingPathComponent("events.jsonl")
        guard FileManager.default.fileExists(atPath: path.path) else { return [] }
        return try String(contentsOf: path, encoding: .utf8).split(separator: "\n").map {
            try JSONDecoder().decode([String: String].self, from: Data($0.utf8))
        }
    }

    func close() {
        if process.isRunning {
            process.terminate()
            process.waitForExit()
        }
        try? FileManager.default.removeItem(at: directory)
    }
}

private func fixtureLoopback(_ address: UnsafePointer<sockaddr>?, _ length: socklen_t) -> Bool {
    guard let address, address.pointee.sa_family == AF_INET, length >= MemoryLayout<sockaddr_in>.size else { return false }
    return address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr == inet_addr("127.0.0.1") }
}
