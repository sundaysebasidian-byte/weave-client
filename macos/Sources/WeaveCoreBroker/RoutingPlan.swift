import Foundation

/// How one session routes traffic. The app builds it; whoever prepares the core validates it.
public struct RoutingPlan: Equatable, Sendable {
    public static let maxProviders = 16
    public static let maxRules = 1024
    public static let maxServices = 8
    public static let maxServiceEntries = 8000

    public enum Mode: UInt8, Sendable, CaseIterable { case rule = 0, global, direct }
    public enum Strategy: UInt8, Sendable, CaseIterable { case fastest = 0, failover, balance }
    public enum DNS: UInt8, Sendable, CaseIterable {
        case standard = 0, privacy, alidns, tencent, cloudflare, google, quad9, mullvad, adblock, family, custom
    }

    /// Where matching traffic leaves. `group` counts providers from the selected one, which is 0.
    public enum Exit: Equatable, Sendable {
        case main, direct, reject
        case group(UInt8, node: String?)
    }

    public enum Matcher: UInt8, Sendable, CaseIterable { case app = 0, domain, suffix, keyword, cidr }

    public struct Rule: Equatable, Sendable {
        public var matcher: Matcher
        public var value: String
        public var exit: Exit
        public init(_ matcher: Matcher, _ value: String, _ exit: Exit) {
            self.matcher = matcher
            self.value = value
            self.exit = exit
        }
    }

    /// One service category: domain entries (`example.com` or `+.example.com`) and networks.
    public struct Service: Equatable, Sendable {
        public var id: String
        public var exit: Exit
        public var domains: [String]
        public var networks: [String]
        public init(id: String, exit: Exit, domains: [String], networks: [String] = []) {
            self.id = id
            self.exit = exit
            self.domains = domains
            self.networks = networks
        }
    }

    public var mode: Mode
    public var strategy: Strategy
    public var dns: DNS
    /// A DoH (`https://`) or DoT (`tls://`) address, used when `dns` is `.custom`.
    public var customDNS: String
    public var cnDirect: Bool
    public var blockSTUN: Bool
    public var ipv6: Bool
    /// Subscriptions other than the selected one that rules send traffic through.
    public var providers: [String]
    public var rules: [Rule]
    public var services: [Service]

    public init(mode: Mode = .rule, strategy: Strategy = .fastest, dns: DNS = .standard, customDNS: String = "",
                cnDirect: Bool = false, blockSTUN: Bool = true, ipv6: Bool = true,
                providers: [String] = [], rules: [Rule] = [], services: [Service] = []) {
        self.mode = mode
        self.strategy = strategy
        self.dns = dns
        self.customDNS = customDNS
        self.cnDirect = cnDirect
        self.blockSTUN = blockSTUN
        self.ipv6 = ipv6
        self.providers = providers
        self.rules = rules
        self.services = services
    }
}

/// A connection the core is carrying now.
public struct CoreConnection: Equatable, Sendable, Identifiable {
    public static let maxCount = 200
    public var id: String
    public var host: String
    public var port: UInt16
    public var network: String
    /// Path of the program that opened it, empty when the core cannot tell.
    public var process: String
    /// The node or `DIRECT` it leaves through.
    public var exit: String
    public var rule: String
    public var upload: UInt64
    public var download: UInt64
    public var started: UInt64

    public init(id: String, host: String, port: UInt16, network: String, process: String, exit: String,
                rule: String, upload: UInt64, download: UInt64, started: UInt64) {
        self.id = id
        self.host = host
        self.port = port
        self.network = network
        self.process = process
        self.exit = exit
        self.rule = rule
        self.upload = upload
        self.download = download
        self.started = started
    }
}
