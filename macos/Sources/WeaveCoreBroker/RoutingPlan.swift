import Foundation

/// How one session routes traffic. The app builds it; whoever prepares the core validates it.
public struct RoutingPlan: Equatable, Sendable {
    public static let maxProviders = 16
    public static let maxRules = 1024
    public static let maxServices = 8
    public static let maxServiceEntries = 8000
    public static let maxGroups = 32
    public static let maxGroupMembers = 512
    public static let maxHops = 5
    public static let maxRuleSets = 32
    public static let maxRuleSetEntries = 200_000
    public static let maxRuleSetBytes = 4 * 1024 * 1024
    public static let maxHosts = 128
    public static let maxPolicyRules = 8192
    public static let maxPatchBytes = 1024 * 1024
    public static let maxPatchNames = 64
    public static let maxBlocked = 4
    public static let maxExclusions = 64

    public enum Mode: UInt8, Sendable, CaseIterable { case rule = 0, global, direct }
    public enum Strategy: UInt8, Sendable, CaseIterable { case fastest = 0, failover, balance }
    public enum DNS: UInt8, Sendable, CaseIterable {
        case standard = 0, privacy, alidns, tencent, cloudflare, google, quad9, mullvad, adblock, family, custom
    }

    /// Where matching traffic leaves. `group` counts providers from the selected one, which is 0.
    public enum Exit: Equatable, Sendable {
        case main, direct, reject
        case group(UInt8, node: String?)
        /// An index into `groups`.
        case custom(UInt8)
    }

    public enum Matcher: UInt8, Sendable, CaseIterable { case app = 0, domain, suffix, keyword, cidr, port, network, process, geosite, geoip, expression }

    public struct Rule: Equatable, Sendable {
        public var matcher: Matcher
        public var value: String
        public var exit: Exit
        /// Extra conditions that must also hold; empty when none. A port or a range, and `tcp` or `udp`.
        public var port: String
        public var transport: String
        public init(_ matcher: Matcher, _ value: String, _ exit: Exit, port: String = "", transport: String = "") {
            self.matcher = matcher
            self.value = value
            self.exit = exit
            self.port = port
            self.transport = transport
        }
    }

    public struct Member: Equatable, Sendable {
        public var provider: UInt8
        public var node: String
        public init(provider: UInt8, node: String) {
            self.provider = provider
            self.node = node
        }
    }

    /// The user's own exit made of chosen nodes. With `hops`, members are dialed through them in order.
    public struct Group: Equatable, Sendable {
        public enum Kind: UInt8, Sendable, CaseIterable { case manual = 0, fastest, failover, balance }
        public var kind: Kind
        public var members: [Member]
        public var hops: [Member]
        public init(kind: Kind, members: [Member], hops: [Member] = []) {
            self.kind = kind
            self.members = members
            self.hops = hops
        }
    }

    /// A downloaded rule list, inlined so the service never fetches anything a plan names.
    public struct RuleSet: Equatable, Sendable {
        public var behavior: UInt8
        public var exit: Exit
        public var entries: [String]
        public init(behavior: UInt8, exit: Exit, entries: [String]) {
            self.behavior = behavior
            self.exit = exit
            self.entries = entries
        }
    }

    /// A fixed address for a name, or a DNS server used for it.
    public struct Override: Equatable, Sendable {
        public var domain: String
        public var value: String
        public init(_ domain: String, _ value: String) {
            self.domain = domain
            self.value = value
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

    /// The user's configuration override. The text is read again by whoever prepares the core; the
    /// names it takes from the app are resolved here.
    public struct Patch: Equatable, Sendable {
        public var text: String
        /// Custom groups, as indexes into `groups`.
        public var groups: [Name]
        /// Subscriptions, numbered like `Exit.group`.
        public var subscriptions: [Name]
        public init(text: String, groups: [Name] = [], subscriptions: [Name] = []) {
            self.text = text
            self.groups = groups
            self.subscriptions = subscriptions
        }
    }

    public struct Name: Equatable, Sendable {
        public var name: String
        public var index: UInt8
        public init(_ name: String, _ index: UInt8) {
            self.name = name
            self.index = index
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
    public var groups: [Group]
    /// The custom group that is the default exit, instead of the selected subscription.
    public var mainGroup: UInt8?
    public var ruleSets: [RuleSet]
    public var hosts: [Override]
    public var dnsPolicy: [Override]
    /// Rules from imported policy modules; they exit `main`, `direct` or `reject` only.
    public var policy: [Rule]
    public var patch: Patch?
    /// Block traffic that would leave outside the tunnel while the core is not carrying it.
    public var killSwitch: Bool
    /// The loopback proxy port other programs can be pointed at; zero picks a free one.
    public var mixedPort: UInt16
    /// Refuse UDP 443 that would go through a node, so browsers use TCP there.
    public var blockQUIC: Bool
    /// Ask DoH servers over HTTP/3 when that answers first.
    public var preferH3: Bool
    /// With the family filter, resolve YouTube without it.
    public var openYouTube: Bool
    /// Networks that stay on the physical interface in TUN mode.
    public var tunExclusions: [String]
    /// Lists refused in every mode. Only `id` and `domains` are used.
    public var blocked: [Service]
    /// Domains routed and resolved like the bundled mainland category.
    public var mainland: [String]

    public init(mode: Mode = .rule, strategy: Strategy = .fastest, dns: DNS = .standard, customDNS: String = "",
                cnDirect: Bool = false, blockSTUN: Bool = true, ipv6: Bool = true,
                providers: [String] = [], rules: [Rule] = [], services: [Service] = [], groups: [Group] = [],
                mainGroup: UInt8? = nil, ruleSets: [RuleSet] = [], hosts: [Override] = [], dnsPolicy: [Override] = [],
                policy: [Rule] = [], patch: Patch? = nil, killSwitch: Bool = false,
                mixedPort: UInt16 = 0, blockQUIC: Bool = false, preferH3: Bool = true, openYouTube: Bool = false,
                tunExclusions: [String] = [], blocked: [Service] = [], mainland: [String] = []) {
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
        self.groups = groups
        self.mainGroup = mainGroup
        self.ruleSets = ruleSets
        self.hosts = hosts
        self.dnsPolicy = dnsPolicy
        self.policy = policy
        self.patch = patch
        self.killSwitch = killSwitch
        self.mixedPort = mixedPort
        self.blockQUIC = blockQUIC
        self.preferH3 = preferH3
        self.openYouTube = openYouTube
        self.tunExclusions = tunExclusions
        self.blocked = blocked
        self.mainland = mainland
    }

    /// Whether a running core can take this plan over from `running`. The listener, the tunnel's
    /// routes and the block are set up once per session.
    public func canReplace(_ running: RoutingPlan) -> Bool {
        mixedPort == running.mixedPort && tunExclusions == running.tunExclusions && killSwitch == running.killSwitch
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
