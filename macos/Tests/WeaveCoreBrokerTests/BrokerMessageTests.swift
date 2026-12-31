import Foundation
import Security
import Testing
@testable import WeaveCoreBroker

@Suite("Mac broker wire boundary")
struct BrokerMessageTests {
    @Test func roundTripsOnlyStructuredRequestsAndReplies() throws {
        let requests: [BrokerRequest] = [.status, .stop, .resolve(host: "xn--bcher-kva.example"), .resolve(host: "::1"), .traffic, .latency,
            .start(provider: "proxies: [{name: 東京, type: socks5, server: example.invalid, port: 9}]", node: "東京"),
            .start(provider: "proxies: []", node: nil)]
        for request in requests { #expect(try BrokerMessage.decodeRequest(BrokerMessage.encode(request)) == request) }
        let replies: [BrokerReply] = [.state(.stopped, mixedPort: nil), .state(.running, mixedPort: 65535),
            .addresses(["8.8.8.8", "2001:4860:4860::8888"]), .failure(.invalidProfile),
            .traffic(CoreTraffic(upload: 0, download: .max, totalUpload: 7, totalDownload: .max)), .latency(milliseconds: 46)]
        for reply in replies { #expect(try BrokerMessage.decodeReply(BrokerMessage.encode(reply)) == reply) }
    }

    @Test func roundTripsARoutingPlanAndTheLiveRequests() throws {
        let plan = RoutingPlan(mode: .global, strategy: .balance, dns: .custom, customDNS: "tls://dns.example.com",
            cnDirect: true, blockSTUN: false, ipv6: false, providers: ["proxies: []", "proxies: [{name: 東京}]"],
            rules: [.init(.app, "/Applications/A B.app", .main), .init(.domain, "example.com", .direct),
                    .init(.suffix, "example.org", .reject), .init(.keyword, "ads", .group(1, node: nil)),
                    .init(.cidr, "10.0.0.0/8", .group(2, node: "東京"))],
            services: [.init(id: "ai", exit: .main, domains: ["+.example.com"], networks: ["192.0.2.0/24"])])
        let connection = CoreConnection(id: "1", host: "example.com", port: 443, network: "tcp", process: "/usr/bin/curl",
                                        exit: "東京", rule: "Match", upload: 1, download: .max, started: 1_700_000_000)
        for request: BrokerRequest in [.start(provider: "proxies: []", node: "Test", plan: plan), .connections, .snapshot,
                                       .closeConnection(id: nil), .closeConnection(id: "abc-1"), .probe(proxy: "1\u{203A}東京")] {
            #expect(try BrokerMessage.decodeRequest(BrokerMessage.encode(request)) == request)
        }
        for reply: BrokerReply in [.connections([]), .connections([connection]),
                                   .snapshot(Array(repeating: connection, count: CoreConnection.maxCount), upload: .max, download: 42),
                                   .connections(Array(repeating: connection, count: CoreConnection.maxCount)), .done] {
            #expect(try BrokerMessage.decodeReply(BrokerMessage.encode(reply)) == reply)
        }
        let frame = try BrokerMessage.encode(BrokerRequest.start(provider: "proxies: []", node: nil, plan: plan))
        for size in 0..<frame.count {
            #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(frame.prefix(size)) }
        }
        var crowded = plan
        crowded.rules = Array(repeating: plan.rules[0], count: RoutingPlan.maxRules + 1)
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(BrokerRequest.start(provider: "a", node: nil, plan: crowded)) }
    }

    @Test func roundTripsGroupsRuleSetsAndOverrides() throws {
        let plan = RoutingPlan(providers: [],
            rules: [.init(.geosite, "netflix", .custom(0), port: "443", transport: "tcp"), .init(.port, "22", .direct)],
            groups: [.init(kind: .failover, members: [.init(provider: 0, node: "東京"), .init(provider: 0, node: "b")],
                           hops: [.init(provider: 0, node: "entry")])],
            mainGroup: 0,
            ruleSets: [.init(behavior: 1, exit: .reject, entries: ["192.0.2.0/24", "2001:db8::/32"])],
            hosts: [.init("router.example.com", "192.0.2.1")],
            dnsPolicy: [.init("+.corp.example", "tls://dns.example.com")])
        let request = BrokerRequest.start(provider: "proxies: []", node: nil, plan: plan)
        #expect(try BrokerMessage.decodeRequest(BrokerMessage.encode(request)) == request)
        var broken = plan
        broken.mainGroup = 1
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(.start(provider: "proxies: []", node: nil, plan: broken)) }
        broken = plan
        broken.groups[0].members = []
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(.start(provider: "proxies: []", node: nil, plan: broken)) }
    }

    @Test func roundTripsPoliciesThePatchAndTheKillSwitch() throws {
        let plan = RoutingPlan(
            rules: [.init(.expression, "(*.example.com | api.test) & tcp", .direct)],
            policy: [.init(.suffix, "ads.example.com", .reject), .init(.process, "com.example$x", .main)],
            patch: .init(text: "rules:\n  - 'DOMAIN,a.example,Family'\n", groups: [.init("Family", 0)],
                         subscriptions: [.init("Airport 東京", 1)]),
            killSwitch: true)
        let request = BrokerRequest.start(provider: "proxies: []", node: nil, plan: plan)
        let frame = try BrokerMessage.encode(request)
        #expect(try BrokerMessage.decodeRequest(frame) == request)
        for size in 0..<frame.count {
            #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(frame.prefix(size)) }
        }
        for request: BrokerRequest in [.unblock, .blocking] {
            #expect(try BrokerMessage.decodeRequest(BrokerMessage.encode(request)) == request)
        }
        for reply: BrokerReply in [.blocking(true), .blocking(false), .failure(.blockFailed)] {
            #expect(try BrokerMessage.decodeReply(BrokerMessage.encode(reply)) == reply)
        }
        var crowded = plan
        crowded.policy = Array(repeating: plan.policy[0], count: RoutingPlan.maxPolicyRules + 1)
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(.start(provider: "a", node: nil, plan: crowded)) }
        crowded = plan
        crowded.patch?.text = String(repeating: "#", count: RoutingPlan.maxPatchBytes + 1)
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(.start(provider: "a", node: nil, plan: crowded)) }
    }

    @Test func roundTripsAReloadWithTheOptionsAddedLater() throws {
        var plan = RoutingPlan(services: [.init(id: "ai", exit: .main, domains: ["+.example.com"], networks: ["192.0.2.0/24"])])
        plan.mixedPort = 65535
        plan.blockQUIC = true
        plan.preferH3 = false
        plan.openYouTube = true
        plan.tunExclusions = ["10.0.0.0/8", "fd00::/8"]
        plan.blocked = [.init(id: "ads", exit: .reject, domains: ["+.ads.example.com"])]
        plan.mainland = ["+.example.cn"]
        let request = BrokerRequest.reload(provider: "proxies: []", node: "東京", plan: plan)
        let frame = try BrokerMessage.encode(request)
        #expect(try BrokerMessage.decodeRequest(frame) == request)
        for size in 0..<frame.count {
            #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(frame.prefix(size)) }
        }
        #expect(try BrokerMessage.decodeReply(BrokerMessage.encode(BrokerReply.failure(.portInUse))) == .failure(.portInUse))
        var crowded = plan
        crowded.tunExclusions = Array(repeating: "10.0.0.0/8", count: RoutingPlan.maxExclusions + 1)
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(.start(provider: "a", node: nil, plan: crowded)) }
        // Only what the core fixes at launch asks for a new session.
        var other = RoutingPlan()
        other.mixedPort = plan.mixedPort
        other.tunExclusions = plan.tunExclusions
        #expect(plan.canReplace(other) && !plan.canReplace(RoutingPlan()))
    }

    /// A reply the client does not expect is dropped, which once lost every background reading.
    @Test func everyRequestAcceptsItsOwnReply() {
        #expect(BrokerReply.snapshot([], upload: 0, download: 0).matches(.snapshot))
        #expect(BrokerReply.connections([]).matches(.connections))
        #expect(BrokerReply.state(.running, mixedPort: 1).matches(.reload(provider: "", node: nil, plan: RoutingPlan())))
        #expect(!BrokerReply.state(.stopped, mixedPort: nil).matches(.reload(provider: "", node: nil, plan: RoutingPlan())))
        #expect(!BrokerReply.connections([]).matches(.snapshot))
    }

    @Test func truncatedUnknownVersionAndTrailingDataAreRejected() throws {
        let original = try BrokerMessage.encode(BrokerRequest.start(provider: "proxies: []", node: "Test"))
        for size in 0..<original.count {
            #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(original.prefix(size)) }
        }
        for position in [0, 4, 5] {
            var frame = original
            frame[position] = 0xff
            #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(frame) }
        }
        #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(original + Data([0])) }
        #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeReply(original) }
        var slice = Data([0]) + original
        slice.removeFirst()
        #expect(try BrokerMessage.decodeRequest(slice) == .start(provider: "proxies: []", node: "Test"))
    }

    @Test func sizeBudgetsAndInvalidUTF8CannotBecomeAllocationsOrPartialProfiles() throws {
        let maximum = String(repeating: "a", count: BrokerMessage.maxProviderBytes)
        #expect(try BrokerMessage.decodeRequest(BrokerMessage.encode(.start(provider: maximum, node: nil))) == .start(provider: maximum, node: nil))
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(BrokerRequest.start(provider: maximum + "a", node: nil)) }
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(BrokerRequest.start(provider: "x", node: String(repeating: "界", count: 107))) }
        var overflow = try BrokerMessage.encode(BrokerRequest.start(provider: "a", node: nil))
        overflow.replaceSubrange(6..<10, with: [255, 255, 255, 255])
        #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(overflow) }
        var invalidUTF8 = try BrokerMessage.encode(BrokerRequest.start(provider: "a", node: nil))
        invalidUTF8[10] = 0xff
        #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(invalidUTF8) }
        #expect(throws: BrokerFailure.self) { try BrokerMessage.decodeRequest(Data(repeating: 0, count: BrokerMessage.maxFrameBytes + 1)) }
    }

    @Test func rejectsURLsControlCharactersAndMalformedResponses() throws {
        for host in ["", "https://example.com", "example.com/path", "a..b", "-name.test", "name-.test", "x\n", "fe80::1%lo0", String(repeating: "a", count: 64) + ".test"] {
            #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(BrokerRequest.resolve(host: host)) }
        }
        for reply: BrokerReply in [.state(.running, mixedPort: nil), .state(.running, mixedPort: 0), .state(.stopped, mixedPort: 9),
                                   .addresses([]), .addresses(["evil.invalid"]), .addresses(Array(repeating: "8.8.8.8", count: 65))] {
            #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(reply) }
        }
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(BrokerRequest.start(provider: "a\0", node: nil)) }
        #expect(throws: BrokerFailure.self) { try BrokerMessage.encode(BrokerRequest.start(provider: "a", node: "a\n")) }
    }

    @Test func productionRequirementIsClosedAndParsesWithSecurityFramework() throws {
        let requirement = try BrokerIdentity.developerIDRequirement(team: "0123456789", identifier: BrokerIdentity.appIdentifier)
        #expect(requirement.contains("anchor apple generic"))
        #expect(requirement.contains("get-task-allow"))
        #expect(throws: BrokerFailure.self) { try BrokerIdentity.developerIDRequirement(team: "\" or true", identifier: "app") }
        #expect(throws: BrokerFailure.self) { try BrokerIdentity.developerIDRequirement(team: "0123456789", identifier: "app\" or true") }
        #expect(throws: BrokerFailure.self) { try BrokerIdentity.validate("malformed signing requirement") }
        // Test runners are ad-hoc; production must not turn their missing team into a wildcard.
        #expect(throws: BrokerFailure.self) { try BrokerIdentity.productionRequirement(peerIdentifier: BrokerIdentity.serviceName, ownIdentifier: BrokerIdentity.appIdentifier) }
    }
}
