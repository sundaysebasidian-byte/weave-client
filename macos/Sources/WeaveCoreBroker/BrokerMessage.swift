import Darwin
import Foundation

public enum BrokerRequest: Equatable, Sendable {
    case start(provider: String, node: String?, plan: RoutingPlan = RoutingPlan())
    /// Hands the running core a new configuration. Its tunnel, ports and open connections stay.
    case reload(provider: String, node: String?, plan: RoutingPlan)
    case stop
    case status
    case resolve(host: String)
    case traffic
    case latency
    case connections
    case snapshot
    /// Every connection when the identifier is nil.
    case closeConnection(id: String?)
    /// Delay through one proxy of the running configuration.
    case probe(proxy: String)
    /// Lifts the block that `RoutingPlan.killSwitch` leaves behind.
    case unblock
    case blocking

    var startsCore: Bool { if case .start = self { true } else { false } }
    var stopsCore: Bool { self == .stop }
}

public enum BrokerState: UInt8, Sendable {
    case stopped = 0, starting, running, stopping, failed
}

public enum BrokerFailure: UInt8, Error, Sendable {
    case invalidRequest = 1, busy, unavailable, unauthorized, invalidProfile, startFailed, stopFailed, dnsFailed, blockFailed, portInUse
}

public struct CoreTraffic: Equatable, Sendable {
    public var upload, download: UInt32
    public var totalUpload, totalDownload: UInt64

    public init(upload: UInt32, download: UInt32, totalUpload: UInt64, totalDownload: UInt64) {
        self.upload = upload
        self.download = download
        self.totalUpload = totalUpload
        self.totalDownload = totalDownload
    }
}

public enum BrokerReply: Equatable, Sendable {
    case state(BrokerState, mixedPort: UInt16?)
    case addresses([String])
    case failure(BrokerFailure)
    /// Bytes during the last second and since the core started.
    case traffic(CoreTraffic)
    /// Zero when the exit did not answer.
    case latency(milliseconds: UInt32)
    case connections([CoreConnection])
    case snapshot([CoreConnection], upload: UInt64, download: UInt64)
    case done
    case blocking(Bool)
}

/// Explicit bounded fields avoid polymorphic object decoding and ignored/duplicate JSON keys.
public enum BrokerMessage {
    public static let maxProviderBytes = 5 * 1024 * 1024
    /// All subscriptions of one session together, plus its rules.
    public static let maxFrameBytes = maxProviderBytes + RoutingPlan.maxRuleSetBytes + 4 * 1024 * 1024
    public static let maxReplyBytes = 512 * 1024
    private static let header = Data([0x57, 0x56, 0x42, 0x52, 6]) // WVBR, protocol version 6

    public static func encode(_ request: BrokerRequest) throws -> Data {
        var writer = Writer()
        switch request {
        case let .start(provider, node, plan), let .reload(provider, node, plan):
            writer.byte(request.startsCore ? 1 : 13)
            try writer.string(provider, limit: maxProviderBytes)
            writer.byte(node == nil ? 0 : 1)
            if let node { try writer.string(node, limit: 320, plain: true) }
            try write(plan, to: &writer)
            guard writer.data.count <= maxFrameBytes else { throw BrokerFailure.invalidRequest }
        case .stop: writer.byte(2)
        case .status: writer.byte(3)
        case let .resolve(host):
            guard validHost(host) else { throw BrokerFailure.invalidRequest }
            writer.byte(4)
            try writer.string(host, limit: 253, plain: true)
        case .traffic: writer.byte(5)
        case .latency: writer.byte(6)
        case .connections: writer.byte(7)
        case .snapshot: writer.byte(12)
        case let .closeConnection(id):
            writer.byte(8)
            writer.byte(id == nil ? 0 : 1)
            if let id {
                guard validIdentifier(id) else { throw BrokerFailure.invalidRequest }
                try writer.string(id, limit: 64, plain: true)
            }
        case let .probe(proxy):
            writer.byte(9)
            try writer.string(proxy, limit: 340, plain: true)
        case .unblock: writer.byte(10)
        case .blocking: writer.byte(11)
        }
        return writer.data
    }

    public static func decodeRequest(_ data: Data) throws -> BrokerRequest {
        var reader = try Reader(data)
        let result: BrokerRequest
        let kind = try reader.byte()
        switch kind {
        case 1, 13:
            let provider = try reader.string(limit: maxProviderBytes)
            let flag = try reader.byte()
            guard flag <= 1 else { throw BrokerFailure.invalidRequest }
            let node = flag == 1 ? try reader.string(limit: 320, plain: true) : nil
            let plan = try readPlan(&reader)
            result = kind == 1 ? .start(provider: provider, node: node, plan: plan) : .reload(provider: provider, node: node, plan: plan)
        case 2: result = .stop
        case 3: result = .status
        case 4:
            let host = try reader.string(limit: 253, plain: true)
            guard validHost(host) else { throw BrokerFailure.invalidRequest }
            result = .resolve(host: host)
        case 5: result = .traffic
        case 6: result = .latency
        case 7: result = .connections
        case 8:
            switch try reader.byte() {
            case 0: result = .closeConnection(id: nil)
            case 1:
                let id = try reader.string(limit: 64, plain: true)
                guard validIdentifier(id) else { throw BrokerFailure.invalidRequest }
                result = .closeConnection(id: id)
            default: throw BrokerFailure.invalidRequest
            }
        case 9: result = .probe(proxy: try reader.string(limit: 340, plain: true))
        case 10: result = .unblock
        case 11: result = .blocking
        case 12: result = .snapshot
        default: throw BrokerFailure.invalidRequest
        }
        try reader.finish()
        return result
    }

    public static func encode(_ reply: BrokerReply) throws -> Data {
        var writer = Writer()
        switch reply {
        case let .state(state, port):
            guard (state == .running && port != nil && port != 0) || (state != .running && port == nil) else { throw BrokerFailure.invalidRequest }
            writer.byte(0x81)
            writer.byte(state.rawValue)
            writer.uint32(UInt32(port ?? 0))
        case let .addresses(addresses):
            guard !addresses.isEmpty, addresses.count <= 64 else { throw BrokerFailure.invalidRequest }
            writer.byte(0x82)
            writer.byte(UInt8(addresses.count))
            for address in addresses {
                guard isAddress(address) else { throw BrokerFailure.invalidRequest }
                try writer.string(address, limit: 45, plain: true)
            }
        case let .failure(error):
            writer.byte(0x83)
            writer.byte(error.rawValue)
        case let .traffic(value):
            writer.byte(0x84)
            writer.uint32(value.upload)
            writer.uint32(value.download)
            writer.uint64(value.totalUpload)
            writer.uint64(value.totalDownload)
        case let .latency(milliseconds):
            writer.byte(0x85)
            writer.uint32(milliseconds)
        case let .connections(connections), let .snapshot(connections, _, _):
            guard connections.count <= CoreConnection.maxCount else { throw BrokerFailure.invalidRequest }
            if case let .snapshot(_, up, down) = reply {
                writer.byte(0x89)
                writer.uint64(up)
                writer.uint64(down)
            } else { writer.byte(0x86) }
            writer.uint16(UInt16(connections.count))
            for item in connections {
                try writer.text(item.id, limit: 64)
                try writer.text(item.host, limit: 253)
                writer.uint16(item.port)
                try writer.text(item.network, limit: 8)
                try writer.text(item.process, limit: 1024)
                try writer.text(item.exit, limit: 340)
                try writer.text(item.rule, limit: 320)
                writer.uint64(item.upload)
                writer.uint64(item.download)
                writer.uint64(item.started)
            }
            guard writer.data.count <= maxReplyBytes else { throw BrokerFailure.invalidRequest }
        case .done: writer.byte(0x87)
        case let .blocking(active):
            writer.byte(0x88)
            writer.byte(active ? 1 : 0)
        }
        return writer.data
    }

    public static func decodeReply(_ data: Data) throws -> BrokerReply {
        guard data.count <= maxReplyBytes else { throw BrokerFailure.invalidRequest }
        var reader = try Reader(data)
        let result: BrokerReply
        let kind = try reader.byte()
        // Only the connection list is allowed to be large.
        guard kind == 0x86 || kind == 0x89 || data.count <= 4096 else { throw BrokerFailure.invalidRequest }
        switch kind {
        case 0x81:
            guard let state = BrokerState(rawValue: try reader.byte()) else { throw BrokerFailure.invalidRequest }
            let port = try reader.uint32()
            guard port <= UInt16.max, (state == .running ? port != 0 : port == 0) else { throw BrokerFailure.invalidRequest }
            result = .state(state, mixedPort: port == 0 ? nil : UInt16(port))
        case 0x82:
            let count = Int(try reader.byte())
            guard count > 0, count <= 64 else { throw BrokerFailure.invalidRequest }
            var addresses: [String] = []
            for _ in 0..<count {
                let address = try reader.string(limit: 45, plain: true)
                guard isAddress(address) else { throw BrokerFailure.invalidRequest }
                addresses.append(address)
            }
            result = .addresses(addresses)
        case 0x83:
            guard let failure = BrokerFailure(rawValue: try reader.byte()) else { throw BrokerFailure.invalidRequest }
            result = .failure(failure)
        case 0x84:
            result = .traffic(CoreTraffic(upload: try reader.uint32(), download: try reader.uint32(),
                                          totalUpload: try reader.uint64(), totalDownload: try reader.uint64()))
        case 0x85: result = .latency(milliseconds: try reader.uint32())
        case 0x86, 0x89:
            let up = kind == 0x89 ? try reader.uint64() : 0
            let down = kind == 0x89 ? try reader.uint64() : 0
            let count = Int(try reader.uint16())
            guard count <= CoreConnection.maxCount else { throw BrokerFailure.invalidRequest }
            var list: [CoreConnection] = []
            for _ in 0..<count {
                list.append(CoreConnection(
                    id: try reader.text(limit: 64), host: try reader.text(limit: 253), port: try reader.uint16(),
                    network: try reader.text(limit: 8), process: try reader.text(limit: 1024),
                    exit: try reader.text(limit: 340), rule: try reader.text(limit: 320),
                    upload: try reader.uint64(), download: try reader.uint64(), started: try reader.uint64()))
            }
            result = kind == 0x89 ? .snapshot(list, upload: up, download: down) : .connections(list)
        case 0x87: result = .done
        case 0x88:
            let flag = try reader.byte()
            guard flag <= 1 else { throw BrokerFailure.invalidRequest }
            result = .blocking(flag == 1)
        default: throw BrokerFailure.invalidRequest
        }
        try reader.finish()
        return result
    }

    private static func write(_ plan: RoutingPlan, to writer: inout Writer) throws {
        guard plan.providers.count < RoutingPlan.maxProviders, plan.rules.count <= RoutingPlan.maxRules,
              plan.services.count <= RoutingPlan.maxServices, plan.groups.count <= RoutingPlan.maxGroups,
              plan.ruleSets.count <= RoutingPlan.maxRuleSets, plan.hosts.count <= RoutingPlan.maxHosts,
              plan.dnsPolicy.count <= RoutingPlan.maxHosts, plan.policy.count <= RoutingPlan.maxPolicyRules,
              plan.blocked.count <= RoutingPlan.maxBlocked, plan.mainland.count <= RoutingPlan.maxServiceEntries,
              plan.tunExclusions.count <= RoutingPlan.maxExclusions,
              plan.mainGroup.map({ Int($0) < plan.groups.count }) ?? true else { throw BrokerFailure.invalidRequest }
        writer.byte(plan.mode.rawValue)
        writer.byte(plan.strategy.rawValue)
        writer.byte(plan.dns.rawValue)
        try writer.text(plan.customDNS, limit: 512)
        let flags = [plan.cnDirect, plan.blockSTUN, plan.ipv6, plan.killSwitch, plan.blockQUIC, plan.preferH3, plan.openYouTube]
        writer.byte(flags.enumerated().reduce(UInt8(0)) { $0 | ($1.element ? 1 << UInt8($1.offset) : 0) })
        writer.uint16(plan.mixedPort)
        writer.byte(UInt8(plan.providers.count))
        for provider in plan.providers { try writer.string(provider, limit: maxProviderBytes) }
        try write(plan.rules, to: &writer)
        for services in [plan.services, plan.blocked] {
            writer.byte(UInt8(services.count))
            for service in services {
                guard service.domains.count + service.networks.count <= RoutingPlan.maxServiceEntries else { throw BrokerFailure.invalidRequest }
                try writer.string(service.id, limit: 32, plain: true)
                try write(service.exit, to: &writer)
                for list in [service.domains, service.networks] { try write(list, to: &writer) }
            }
        }
        for list in [plan.mainland, plan.tunExclusions] { try write(list, to: &writer) }
        writer.byte(UInt8(plan.groups.count))
        for group in plan.groups {
            guard !group.members.isEmpty, group.members.count <= RoutingPlan.maxGroupMembers,
                  group.hops.count <= RoutingPlan.maxHops else { throw BrokerFailure.invalidRequest }
            writer.byte(group.kind.rawValue)
            for list in [group.members, group.hops] {
                writer.uint16(UInt16(list.count))
                for member in list {
                    writer.byte(member.provider)
                    try writer.string(member.node, limit: 320, plain: true)
                }
            }
        }
        writer.byte(plan.mainGroup ?? 255)
        writer.byte(UInt8(plan.ruleSets.count))
        var total = 0, bytes = 0
        for set in plan.ruleSets {
            total += set.entries.count
            bytes += set.entries.reduce(0) { $0 + $1.utf8.count + 4 }
            guard total <= RoutingPlan.maxRuleSetEntries, bytes <= RoutingPlan.maxRuleSetBytes,
                  !set.entries.isEmpty else { throw BrokerFailure.invalidRequest }
            writer.byte(set.behavior)
            try write(set.exit, to: &writer)
            writer.uint32(UInt32(set.entries.count))
            for entry in set.entries { try writer.string(entry, limit: 300, plain: true) }
        }
        for list in [plan.hosts, plan.dnsPolicy] {
            writer.byte(UInt8(list.count))
            for item in list {
                try writer.string(item.domain, limit: 260, plain: true)
                try writer.string(item.value, limit: 512, plain: true)
            }
        }
        try write(plan.policy, to: &writer)
        writer.byte(plan.patch == nil ? 0 : 1)
        if let patch = plan.patch {
            try writer.string(patch.text, limit: RoutingPlan.maxPatchBytes)
            for list in [patch.groups, patch.subscriptions] {
                guard list.count <= RoutingPlan.maxPatchNames else { throw BrokerFailure.invalidRequest }
                writer.byte(UInt8(list.count))
                for item in list {
                    try writer.string(item.name, limit: 8192, plain: true)
                    writer.byte(item.index)
                }
            }
        }
    }

    private static func write(_ list: [String], to writer: inout Writer) throws {
        writer.uint16(UInt16(list.count))
        for entry in list { try writer.string(entry, limit: 260, plain: true) }
    }

    private static func readList(_ reader: inout Reader, limit: Int) throws -> [String] {
        let count = Int(try reader.uint16())
        guard count <= limit else { throw BrokerFailure.invalidRequest }
        var list: [String] = []
        for _ in 0..<count { list.append(try reader.string(limit: 260, plain: true)) }
        return list
    }

    private static func readServices(_ reader: inout Reader, limit: Int) throws -> [RoutingPlan.Service] {
        let count = Int(try reader.byte())
        guard count <= limit else { throw BrokerFailure.invalidRequest }
        var services: [RoutingPlan.Service] = []
        for _ in 0..<count {
            let id = try reader.string(limit: 32, plain: true)
            let exit = try readExit(&reader)
            let domains = try readList(&reader, limit: RoutingPlan.maxServiceEntries)
            let networks = try readList(&reader, limit: RoutingPlan.maxServiceEntries - domains.count)
            services.append(.init(id: id, exit: exit, domains: domains, networks: networks))
        }
        return services
    }

    private static func write(_ rules: [RoutingPlan.Rule], to writer: inout Writer) throws {
        writer.uint16(UInt16(rules.count))
        for rule in rules {
            writer.byte(rule.matcher.rawValue)
            try writer.string(rule.value, limit: 1024, plain: true)
            try write(rule.exit, to: &writer)
            try writer.text(rule.port, limit: 11)
            try writer.text(rule.transport, limit: 3)
        }
    }

    private static func readRules(_ reader: inout Reader, limit: Int) throws -> [RoutingPlan.Rule] {
        let count = Int(try reader.uint16())
        guard count <= limit else { throw BrokerFailure.invalidRequest }
        var rules: [RoutingPlan.Rule] = []
        for _ in 0..<count {
            guard let matcher = RoutingPlan.Matcher(rawValue: try reader.byte()) else { throw BrokerFailure.invalidRequest }
            let value = try reader.string(limit: 1024, plain: true)
            let exit = try readExit(&reader)
            let port = try reader.text(limit: 11)
            rules.append(.init(matcher, value, exit, port: port, transport: try reader.text(limit: 3)))
        }
        return rules
    }

    private static func readPlan(_ reader: inout Reader) throws -> RoutingPlan {
        var plan = RoutingPlan()
        guard let mode = RoutingPlan.Mode(rawValue: try reader.byte()),
              let strategy = RoutingPlan.Strategy(rawValue: try reader.byte()),
              let dns = RoutingPlan.DNS(rawValue: try reader.byte()) else { throw BrokerFailure.invalidRequest }
        plan.mode = mode
        plan.strategy = strategy
        plan.dns = dns
        plan.customDNS = try reader.text(limit: 512)
        let flags = try reader.byte()
        guard flags < 128 else { throw BrokerFailure.invalidRequest }
        plan.cnDirect = flags & 1 != 0
        plan.blockSTUN = flags & 2 != 0
        plan.ipv6 = flags & 4 != 0
        plan.killSwitch = flags & 8 != 0
        plan.blockQUIC = flags & 16 != 0
        plan.preferH3 = flags & 32 != 0
        plan.openYouTube = flags & 64 != 0
        plan.mixedPort = try reader.uint16()
        let providers = Int(try reader.byte())
        guard providers < RoutingPlan.maxProviders else { throw BrokerFailure.invalidRequest }
        for _ in 0..<providers { plan.providers.append(try reader.string(limit: maxProviderBytes)) }
        plan.rules = try readRules(&reader, limit: RoutingPlan.maxRules)
        plan.services = try readServices(&reader, limit: RoutingPlan.maxServices)
        plan.blocked = try readServices(&reader, limit: RoutingPlan.maxBlocked)
        plan.mainland = try readList(&reader, limit: RoutingPlan.maxServiceEntries)
        plan.tunExclusions = try readList(&reader, limit: RoutingPlan.maxExclusions)
        let groups = Int(try reader.byte())
        guard groups <= RoutingPlan.maxGroups else { throw BrokerFailure.invalidRequest }
        for _ in 0..<groups {
            guard let kind = RoutingPlan.Group.Kind(rawValue: try reader.byte()) else { throw BrokerFailure.invalidRequest }
            var lists: [[RoutingPlan.Member]] = []
            for limit in [RoutingPlan.maxGroupMembers, RoutingPlan.maxHops] {
                let count = Int(try reader.uint16())
                guard count <= limit else { throw BrokerFailure.invalidRequest }
                var list: [RoutingPlan.Member] = []
                for _ in 0..<count {
                    let provider = try reader.byte()
                    list.append(.init(provider: provider, node: try reader.string(limit: 320, plain: true)))
                }
                lists.append(list)
            }
            guard !lists[0].isEmpty else { throw BrokerFailure.invalidRequest }
            plan.groups.append(.init(kind: kind, members: lists[0], hops: lists[1]))
        }
        let main = try reader.byte()
        if main != 255 {
            guard Int(main) < plan.groups.count else { throw BrokerFailure.invalidRequest }
            plan.mainGroup = main
        }
        let sets = Int(try reader.byte())
        guard sets <= RoutingPlan.maxRuleSets else { throw BrokerFailure.invalidRequest }
        var total = 0
        for _ in 0..<sets {
            let behavior = try reader.byte()
            let exit = try readExit(&reader)
            let count = Int(try reader.uint32())
            guard behavior < 3, count > 0, count <= RoutingPlan.maxRuleSetEntries - total else { throw BrokerFailure.invalidRequest }
            total += count
            var entries: [String] = []
            entries.reserveCapacity(min(count, 4096))
            for _ in 0..<count { entries.append(try reader.string(limit: 300, plain: true)) }
            plan.ruleSets.append(.init(behavior: behavior, exit: exit, entries: entries))
        }
        for position in 0..<2 {
            let count = Int(try reader.byte())
            guard count <= RoutingPlan.maxHosts else { throw BrokerFailure.invalidRequest }
            for _ in 0..<count {
                let domain = try reader.string(limit: 260, plain: true)
                let item = RoutingPlan.Override(domain, try reader.string(limit: 512, plain: true))
                if position == 0 { plan.hosts.append(item) } else { plan.dnsPolicy.append(item) }
            }
        }
        plan.policy = try readRules(&reader, limit: RoutingPlan.maxPolicyRules)
        switch try reader.byte() {
        case 0: break
        case 1:
            var patch = RoutingPlan.Patch(text: try reader.string(limit: RoutingPlan.maxPatchBytes))
            for position in 0..<2 {
                let count = Int(try reader.byte())
                guard count <= RoutingPlan.maxPatchNames else { throw BrokerFailure.invalidRequest }
                for _ in 0..<count {
                    let name = try reader.string(limit: 8192, plain: true)
                    let item = RoutingPlan.Name(name, try reader.byte())
                    if position == 0 { patch.groups.append(item) } else { patch.subscriptions.append(item) }
                }
            }
            plan.patch = patch
        default: throw BrokerFailure.invalidRequest
        }
        return plan
    }

    private static func write(_ exit: RoutingPlan.Exit, to writer: inout Writer) throws {
        switch exit {
        case .main: writer.byte(0)
        case .direct: writer.byte(1)
        case .reject: writer.byte(2)
        case let .group(provider, node):
            writer.byte(node == nil ? 3 : 4)
            writer.byte(provider)
            if let node { try writer.string(node, limit: 320, plain: true) }
        case let .custom(index):
            writer.byte(5)
            writer.byte(index)
        }
    }

    private static func readExit(_ reader: inout Reader) throws -> RoutingPlan.Exit {
        switch try reader.byte() {
        case 0: return .main
        case 1: return .direct
        case 2: return .reject
        case 3: return .group(try reader.byte(), node: nil)
        case 4:
            let provider = try reader.byte()
            return .group(provider, node: try reader.string(limit: 320, plain: true))
        case 5: return .custom(try reader.byte())
        default: throw BrokerFailure.invalidRequest
        }
    }

    private static func validIdentifier(_ value: String) -> Bool {
        !value.isEmpty && value.utf8.count <= 64 &&
        value.utf8.allSatisfy { (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 }
    }

    private static func isAddress(_ value: String) -> Bool {
        guard !value.isEmpty, value.utf8.allSatisfy({ (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0) || $0 == 46 || $0 == 58 }) else { return false }
        var ipv4 = in_addr(), ipv6 = in6_addr()
        return value.withCString { inet_pton(AF_INET, $0, &ipv4) == 1 || inet_pton(AF_INET6, $0, &ipv6) == 1 }
    }

    private static func validHost(_ host: String) -> Bool {
        guard !host.isEmpty, host.utf8.count <= 253 else { return false }
        if isAddress(host) { return true }
        let name = host.hasSuffix(".") ? String(host.dropLast()) : host
        return name.split(separator: ".", omittingEmptySubsequences: false).allSatisfy { label in
            !label.isEmpty && label.utf8.count <= 63 && label.first != "-" && label.last != "-" &&
            label.utf8.allSatisfy { (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }
        }
    }

    private static func check(_ string: String, limit: Int, plain: Bool) throws {
        guard !string.isEmpty, string.utf8.count <= limit, !string.contains("\0"),
              !plain || !string.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else {
            throw BrokerFailure.invalidRequest
        }
    }

    private struct Writer {
        var data = header
        mutating func byte(_ value: UInt8) { data.append(value) }
        mutating func uint16(_ value: UInt16) {
            byte(UInt8(truncatingIfNeeded: value))
            byte(UInt8(truncatingIfNeeded: value >> 8))
        }
        mutating func uint32(_ value: UInt32) {
            for shift in stride(from: 0, to: 32, by: 8) { byte(UInt8(truncatingIfNeeded: value >> shift)) }
        }
        mutating func uint64(_ value: UInt64) {
            for shift in stride(from: 0, to: 64, by: 8) { byte(UInt8(truncatingIfNeeded: value >> shift)) }
        }
        /// Unlike `string`, empty is allowed.
        mutating func text(_ value: String, limit: Int) throws {
            guard value.utf8.count <= limit, !value.contains("\0") else { throw BrokerFailure.invalidRequest }
            uint32(UInt32(value.utf8.count))
            data.append(contentsOf: value.utf8)
        }
        mutating func string(_ value: String, limit: Int, plain: Bool = false) throws {
            try check(value, limit: limit, plain: plain)
            uint32(UInt32(value.utf8.count))
            data.append(contentsOf: value.utf8)
        }
    }

    private struct Reader {
        let data: Data
        var offset = header.count
        init(_ data: Data) throws {
            guard data.count >= header.count + 1, data.count <= maxFrameBytes, data.prefix(header.count) == header else { throw BrokerFailure.invalidRequest }
            self.data = data
        }
        mutating func byte() throws -> UInt8 {
            guard offset < data.count else { throw BrokerFailure.invalidRequest }
            defer { offset += 1 }
            return data[data.startIndex + offset]
        }
        mutating func uint16() throws -> UInt16 {
            let low = UInt16(try byte())
            return low | UInt16(try byte()) << 8
        }
        mutating func uint32() throws -> UInt32 {
            var result: UInt32 = 0
            for shift in stride(from: 0, to: 32, by: 8) { result |= UInt32(try byte()) << shift }
            return result
        }
        mutating func uint64() throws -> UInt64 {
            var result: UInt64 = 0
            for shift in stride(from: 0, to: 64, by: 8) { result |= UInt64(try byte()) << shift }
            return result
        }
        mutating func text(limit: Int) throws -> String {
            let count = Int(try uint32())
            guard count <= limit, count <= data.count - offset else { throw BrokerFailure.invalidRequest }
            let start = data.startIndex + offset
            guard let string = String(data: data[start..<start + count], encoding: .utf8), !string.contains("\0") else {
                throw BrokerFailure.invalidRequest
            }
            offset += count
            return string
        }
        mutating func string(limit: Int, plain: Bool = false) throws -> String {
            let count = Int(try uint32())
            guard count <= limit, count <= data.count - offset else { throw BrokerFailure.invalidRequest }
            let start = data.startIndex + offset
            guard let string = String(data: data[start..<start + count], encoding: .utf8) else { throw BrokerFailure.invalidRequest }
            offset += count
            try check(string, limit: limit, plain: plain)
            return string
        }
        func finish() throws { guard offset == data.count else { throw BrokerFailure.invalidRequest } }
    }
}
