import Darwin
import Foundation
import Testing
import WeaveCoreBroker
@testable import WeaveCoreRuntime
@testable import WeaveMac

private let repository = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
private let coreURL = repository.appendingPathComponent("macos/Resources/mihomo")
private let geodata = repository.appendingPathComponent("app/src/main/assets/geodata")

private func temporaryRoot() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("WeaveLive-\(UUID())")
}

private func lists() throws -> PolicyLists {
    let text = try String(contentsOf: repository.appendingPathComponent("macos/Resources/policies/lists.txt"), encoding: .utf8)
    return try #require(PolicyLists(text: text))
}

/// A small Python server for one test. It prints its port, then whatever the test asks it to record.
private final class Helper {
    private let process = Process()
    private let output = Pipe()
    let port: UInt16

    init(_ script: String) async throws {
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = ["-I", "-u", "-c", script]
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        try process.run()
        let file = output.fileHandleForReading
        let line = await withCheckedContinuation { continuation in
            Thread {
                var line = Data()
                while let byte = try? file.read(upToCount: 1), byte != Data([10]) { line += byte }
                continuation.resume(returning: String(decoding: line, as: UTF8.self))
            }.start()
        }
        port = try #require(UInt16(line))
    }

    /// Everything printed after the port.
    func finish() -> String {
        if process.isRunning { process.terminate() }
        process.waitForExit()
        return String(decoding: (try? output.fileHandleForReading.readToEnd()) ?? Data(), as: UTF8.self)
    }
}

/// An HTTP proxy that answers any request itself with its name, and `/slow` with twenty lines over three seconds.
private let origin = """
import http.server, socketserver, time
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_CONNECT(self):
        self.send_response(200); self.end_headers(); self.close_connection = False
    def do_GET(self):
        self.send_response(200); self.send_header('Connection', 'close'); self.end_headers()
        for _ in range(20 if 'slow' in self.path else 1):
            self.wfile.write(b'origin\\n'); self.wfile.flush()
            if 'slow' in self.path: time.sleep(.15)
class S(socketserver.ThreadingMixIn, http.server.HTTPServer): daemon_threads = True
s = S(('127.0.0.1', 0), H); print(s.server_port); s.serve_forever()
"""

private func curl(_ url: String, through port: UInt16, seconds: Int = 5) -> (Process, Pipe) {
    let process = Process(), output = Pipe()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/curl")
    process.arguments = ["-sN", "--fail", "--noproxy", "", "--max-time", String(seconds), "--proxy", "http://127.0.0.1:\(port)", url]
    process.environment = [:]
    process.standardOutput = output
    return (process, output)
}

private func fetch(_ url: String, through port: UInt16) async throws -> String {
    let (process, output) = curl(url, through: port)
    try process.run()
    return await text(of: output)
}

/// Waits on a thread of its own, as the shared ones also drive every other test.
private func text(of output: Pipe) async -> String {
    let file = output.fileHandleForReading
    return await withCheckedContinuation { continuation in
        Thread { continuation.resume(returning: String(decoding: file.readDataToEndOfFile(), as: UTF8.self)) }.start()
    }
}

@Suite("Changes to a running session", .serialized)
struct LiveChangesTests {
    private func payload(_ port: UInt16) -> String { "proxies: [{name: Fixture, type: http, server: 127.0.0.1, port: \(port)}]" }

    @Test func aReloadChangesNewRequestsAndKeepsOpenOnes() async throws {
        let server = try await Helper(origin)
        defer { _ = server.finish() }
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let open = RoutingPlan(rules: [.init(.suffix, "other-fixture.com", .direct)])
        let first = try CoreRuntime.prepare(provider: payload(server.port), selectedNodeName: "Fixture", plan: open, enableTun: false, root: root)
        let core = try CoreProcess(executable: coreURL, runtime: first, environment: .isolated, onExit: {})
        do {
            try await CoreRuntime.waitUntilReady(runtime: first, pid: core.processIdentifier, requireTun: false)
            #expect(try await fetch("http://a.live-fixture.com/", through: first.mixedPort) == "origin\n")
            let (long, output) = curl("http://a.live-fixture.com/slow", through: first.mixedPort, seconds: 20)
            try long.run()
            try await Task.sleep(for: .milliseconds(500))

            // Everything at once, with data files the session did not need before.
            var next = open
            next.cnDirect = true
            next.blockQUIC = true
            next.rules = [.init(.suffix, "live-fixture.com", .reject)]
            next.blocked = [.init(id: "ads", exit: .reject, domains: try lists().ads)]
            let second = try await CoreRuntime.reload(first, provider: payload(server.port), selectedNodeName: nil, plan: next,
                                                      geodata: geodata, enableTun: false)
            #expect(core.isRunning && second.mixedPort == first.mixedPort)
            #expect(try await fetch("http://a.live-fixture.com/", through: first.mixedPort) != "origin\n")
            #expect(try await fetch("http://b.open-fixture.com/", through: first.mixedPort) == "origin\n")

            // A node the core cannot build changes nothing.
            await #expect(throws: (any Error).self) {
                try await CoreRuntime.reload(second, provider: "proxies: [{name: Bad, type: vmess, server: 127.0.0.1, port: 443, uuid: 11111111-1111-4111-8111-111111111111, alterId: 0, cipher: not-a-cipher}]",
                                             selectedNodeName: "Bad", plan: open, enableTun: false)
            }
            #expect(try await fetch("http://a.live-fixture.com/", through: first.mixedPort) != "origin\n")
            #expect(try await fetch("http://b.open-fixture.com/", through: first.mixedPort) == "origin\n")

            let lines = await text(of: output)
            #expect(lines.split(separator: "\n").count == 20)
        } catch {
            _ = await core.stop()
            throw error
        }
        #expect(await core.stop())
        #expect(try first.directory.removeAfterCoreExit())
    }

    @Test(arguments: [RoutingPlan.Mode.rule, .global, .direct])
    func theCoreAcceptsEveryNewOption(mode: RoutingPlan.Mode) async throws {
        let lists = try lists()
        var plan = RoutingPlan(mode: mode, strategy: .fastest, dns: .family, cnDirect: true,
            rules: [.init(.app, "/Applications/A, B (1).app", .main), .init(.suffix, "example.org", .main, port: "443", transport: "udp")],
            dnsPolicy: [.init("+.corp.weave-fixture.com", "udp://192.0.2.53:5353"), .init("lab.weave-fixture.cn", "tcp://[2001:db8::53]")])
        plan.blockQUIC = true
        plan.openYouTube = true
        plan.tunExclusions = ["10.0.0.0/8", "100.64.0.0/10", "fd00:1234::/32"]
        plan.blocked = [.init(id: "adult", exit: .reject, domains: lists.adult), .init(id: "ads", exit: .reject, domains: lists.ads)]
        plan.mainland = lists.mainland
        for tun in [false, true] {
            let root = temporaryRoot()
            defer { try? FileManager.default.removeItem(at: root) }
            let runtime = try CoreRuntime.prepare(provider: "proxies: [{name: A, type: http, server: 127.0.0.1, port: 9}, {name: B, type: http, server: 127.0.0.1, port: 9}]",
                                                  selectedNodeName: nil, plan: plan, geodata: geodata, enableTun: tun, root: root)
            let yaml = try String(contentsOf: runtime.directory.url.appendingPathComponent("config.yaml"), encoding: .utf8)
            #expect(yaml.contains("route-exclude-address") == tun)
            #expect(yaml.contains("SUB-RULE") == (mode != .direct))
            #expect(yaml.contains("prefer-h3: true") && yaml.contains("cache-algorithm: \"arc\""))
            #expect(runtime.delayGroups.values.map { $0 } == [["A", "B"]])
            // The core takes the first server that matches, so single names come before the mainland list.
            if mode == .rule {
                let lab = try #require(yaml.range(of: "\"lab.weave-fixture.cn\":"))
                let china = try #require(yaml.range(of: "\"geosite:cn\": "))
                #expect(lab.lowerBound < china.lowerBound)
            }
            #expect(yaml.contains("find-process-mode: \(mode == .rule ? "strict" : "off")"))
            let check = try CoreProcess(executable: coreURL, runtime: runtime, mode: .checkConfiguration, environment: .isolated, onExit: {})
            #expect(try await check.waitForExit(timeout: .seconds(30)) == 0)
            #expect(try runtime.directory.removeAfterCoreExit())
        }
    }

    @Test func aFixedPortIsUsedOrReportedAsTaken() async throws {
        let server = try await Helper(origin)
        defer { _ = server.finish() }
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        var plan = RoutingPlan()
        plan.mixedPort = server.port
        #expect(throws: BrokerFailure.portInUse) {
            try CoreRuntime.prepare(provider: payload(9), selectedNodeName: nil, plan: plan, enableTun: false, root: root)
        }
        _ = server.finish()
        let runtime = try CoreRuntime.prepare(provider: payload(9), selectedNodeName: nil, plan: plan, enableTun: false, root: root)
        #expect(runtime.mixedPort == server.port)
        #expect(try runtime.directory.removeAfterCoreExit())
        plan.mixedPort = 80
        #expect(throws: (any Error).self) {
            try CoreRuntime.prepare(provider: payload(9), selectedNodeName: nil, plan: plan, enableTun: false, root: root)
        }
    }

    @Test func settingsReachThePlanAndOldOnesKeepTheirDefaults() throws {
        let subscription = MacSubscription(id: UUID(), name: "One", source: "", payload: payload(9), nodeCount: 1, updatedAt: .distantPast)
        func build(_ settings: RoutingSettings) throws -> RoutingPlan {
            try RoutingBuilder.build(settings, subscriptions: [subscription], selected: subscription.id,
                                     nodes: [subscription.id: ["Fixture"]], catalog: nil, lists: lists()).plan
        }
        let old = try JSONDecoder().decode(RoutingSettings.self, from: Data(#"{"mode":"rule","dns":"family"}"#.utf8))
        #expect(old == { var value = RoutingSettings(); value.dns = .family; return value }())
        let before = try build(old)
        #expect(before.mixedPort == 0 && !before.blockQUIC && !before.openYouTube && before.preferH3)
        #expect(before.blocked.isEmpty && before.tunExclusions.isEmpty && !before.mainland.isEmpty)

        var settings = old
        settings.fixedPort = 7890
        settings.blockQUIC = true
        settings.preferH3 = false
        settings.restrictYouTube = false
        settings.blockAds = true
        settings.blockAdult = true
        settings.cnDirect = false
        settings.tunExclusions = ["10.0.0.0/8"]
        settings.dnsRules = [DomainOverride(domain: "corp.example.com", value: "192.0.2.53")]
        #expect(try JSONDecoder().decode(RoutingSettings.self, from: JSONEncoder().encode(settings)) == settings)
        let after = try build(settings)
        #expect(after.mixedPort == 7890 && after.blockQUIC && after.openYouTube && !after.preferH3)
        #expect(after.blocked.map(\.id) == ["adult", "ads"] && after.mainland.isEmpty)
        #expect(after.tunExclusions == ["10.0.0.0/8"])
        #expect(after.dnsPolicy == [.init("corp.example.com", "udp://192.0.2.53")])
        #expect(!after.canReplace(before))
        settings.tunExclusions = ["0.0.0.0/0"]
        #expect(throws: (any Error).self) { try build(settings) }

        func explain(_ host: String, _ change: (inout RoutingSettings) -> Void) throws -> ExitChoice? {
            var settings = RoutingSettings()
            change(&settings)
            return RouteExplanation.explain(host, settings: settings, ruleEntries: [:], catalog: nil, lists: try lists()).exit
        }
        #expect(try explain("www.wps.cn") { _ in } == nil)
        #expect(try explain("a.wpscdn.com") { _ in } == .direct)
        #expect(try explain("googleads.g.doubleclick.net") { $0.blockAds = true } == .reject)
        #expect(try explain("googleads.g.doubleclick.net") { $0.blockAds = true; $0.mode = .direct } == .reject)
        #expect(try explain("googleads.g.doubleclick.net") { $0.cnDirect = false } == .main)
    }

    @Test func serversForOneDomainMayBePlainAddresses() throws {
        for (value, server) in [("192.0.2.53", "udp://192.0.2.53"), ("192.0.2.53:5353", "udp://192.0.2.53:5353"),
                                ("udp://192.0.2.53", "udp://192.0.2.53"), ("tcp://192.0.2.53:53", "tcp://192.0.2.53:53"),
                                ("2001:db8::53", "udp://[2001:db8::53]"), ("[2001:db8::53]:5353", "udp://[2001:db8::53]:5353"),
                                ("https://dns.example/dns-query", "https://dns.example/dns-query"), ("tls://dns.example", "tls://dns.example")] {
            #expect(try CoreConfiguration.domainResolver(value) == server)
        }
        for value in ["", "dns.example", "udp://dns.example", "192.0.2.53:0", "192.0.2.53:99999", "[192.0.2.53]", "ftp://192.0.2.53", "192.0.2.53'"] {
            #expect(throws: (any Error).self) { try CoreConfiguration.domainResolver(value) }
        }
    }
}

@Suite("Choosing a steady exit")
struct ExitQualityTests {
    @Test func lossAndJitterOutweighASmallerDelay() {
        let steady = ExitScore([82, 80, 81, 83, 80, 82, 81, 80, 82, 81])
        let lossy = ExitScore([40, 41, 0, 40, 42, 40, 41, 40, 0, 40])
        let shaky = ExitScore([45, 40, 260, 42, 41, 180, 44, 43, 41, 300])
        #expect(steady.value < lossy.value && steady.value < shaky.value)
        #expect(ExitScore.choose(["steady": steady, "lossy": lossy, "shaky": shaky], current: "lossy") == "steady")
        #expect(ExitScore([0, 0]).value == .infinity)
        #expect(ExitScore.choose(["dead": ExitScore([0, 0])], current: "dead") == nil)
    }

    @Test func aSlightlyBetterNodeDoesNotTakeOver() {
        let current = ExitScore([100, 100, 100]), better = ExitScore([85, 85, 85]), muchBetter = ExitScore([40, 40, 40])
        #expect(ExitScore.choose(["a": current, "b": better], current: "a") == "a")
        #expect(ExitScore.choose(["a": current, "b": muchBetter], current: "a") == "b")
        #expect(ExitScore.choose(["a": current, "b": better], current: nil) == "b")
        var long = ExitScore()
        for _ in 0..<10 { long.add([1, 2, 3]) }
        #expect(long.samples.count == ExitScore.maxSamples)
    }

    /// A stand-in controller whose quicker node loses every third request.
    @Test func theGroupIsFixedOnTheNodeThatHoldsUp() async throws {
        let controller = try await Helper("""
        import http.server, json, socketserver, threading, time
        count = {}
        class H(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a): pass
            def reply(self, code, body=b''):
                self.send_response(code); self.send_header('Content-Length', str(len(body))); self.end_headers(); self.wfile.write(body)
            def do_GET(self):
                if self.path == '/proxies':
                    url = 'https://www.gstatic.com/generate_204'
                    nodes = {n: {'extra': {url: {'history': [{'delay': d}]}}} for n, d in (('Quick / 1', 40), ('Steady', 70), ('Dead', 0))}
                    nodes['DIRECT'] = {'extra': None}
                    return self.reply(200, json.dumps({'proxies': nodes}).encode())
                if '/delay' in self.path:
                    quick = 'Quick' in self.path; n = count[quick] = count.get(quick, 0) + 1
                    if quick and n % 3 == 0: return self.reply(504)
                    return self.reply(200, json.dumps({'delay': 40 if quick else 70}).encode())
                self.reply(404)
            def do_PUT(self):
                name = json.loads(self.rfile.read(int(self.headers['Content-Length'])))['name']
                print(self.path, name, self.headers['Authorization'])
                self.reply(204)
        class S(socketserver.ThreadingMixIn, http.server.HTTPServer): daemon_threads = True
        s = S(('127.0.0.1', 0), H); print(s.server_port); s.serve_forever()
        """)
        let root = temporaryRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        var runtime = MacRuntime(directory: try RuntimeDirectory(root: root), mixedPort: 1, controllerPort: controller.port, secret: "s",
                                 tunDevice: "utun1", readinessListenPort: 2, readinessTargetPort: 3)
        let members = ["Quick / 1", "Steady", "Dead"]
        runtime.delayGroups = ["group.auto": members]
        let quality = ExitQuality(first: .milliseconds(50))
        await quality.follow(runtime)
        for _ in 0..<200 {
            if await quality.choice(of: members) != nil { break }
            try await Task.sleep(for: .milliseconds(50))
        }
        #expect(await quality.choice(of: members) == "Steady")
        // The same nodes under the new names of a reload start out on the node already found.
        runtime.delayGroups = ["next.auto": members]
        await quality.follow(runtime)
        await quality.stop()
        #expect(controller.finish() == "/proxies/group.auto Steady Bearer s\n/proxies/next.auto Steady Bearer s\n")
    }
}
