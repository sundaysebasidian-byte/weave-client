import Foundation
import WeaveImport
import Yams

/// A subscription in any supported format, read for import: what the core cannot use is set aside
/// instead of failing the rest. Mirrors Android's ClashProviderResolver for node collections.
package struct SubscriptionContent: @unchecked Sendable {
    /// A node collection kept at another address (`proxy-providers`), to be downloaded by the caller.
    package struct Collection: Sendable, Hashable {
        package let name: String
        /// As written; may be relative to the subscription's own address.
        package let address: String
        package let headers: [String: [String]]
    }

    package enum Download: Sendable {
        case text(String)
        case failed
    }

    package struct Nodes: Sendable {
        package let payload: String
        package let names: [String]
        package let skipped: [SkippedNode]
        /// Names of collections that could not be downloaded.
        package let missing: [String]
    }

    private enum Source {
        case entries([Node])
        case collection(Collection)
    }

    package private(set) var collections: [Collection] = []
    private var entries: [Node] = []
    private var sources: [(rules: ProviderRules, source: Source)] = []
    private var skipped: [SkippedNode] = []

    private static let maxCollections = 16
    package static let maxNodes = 10_000

    package init(_ text: String, account: (user: String, password: String)? = nil) throws {
        try self.init(text, account: account, nested: false)
    }

    private init(_ text: String, account: (user: String, password: String)?, nested: Bool) throws {
        var text = NodeImport.clean(text)
        for _ in 0..<4 {
            guard !NodeImport.isWebPage(text) else { throw WeaveMacError.message("订阅地址返回的是网页，不是订阅内容") }
            if Self.hasNodeSection(text) {
                try readClash(text, nested: nested)
                return
            }
            if let account, OpenVPNReader.matches(text) {
                text = try OpenVPNReader.withAccount(text, user: account.user, password: account.password)
            }
            if let result = try NodeImport.read(text) {
                entries = result.converted.nodes.map { OverrideDocument.node(.map($0)) }
                skipped = result.skipped
                return
            }
            guard let inner = NodeImport.unwrap(text) else { break }
            text = inner
        }
        throw WeaveMacError.message(text.isEmpty ? "订阅内容为空" : "未识别到受支持的节点或配置")
    }

    /// `proxies:` or `proxy-providers:` holding a collection, in block, flow or JSON form. A share
    /// link list whose caption merely says "proxies: nearby servers" does not count.
    static func hasNodeSection(_ text: String) -> Bool {
        guard text.contains("prox") else { return false }
        // Not String.range(of:), which on macOS misses a match that ends with a line break.
        let pattern = #"(?:^|[\n\r,{])[ \t]*["']?(?:proxies|proxy-providers)["']?[ \t]*:[ \t]*(?:&\S+[ \t]*)?(?:$|[\r\n#\[{]|\*\S)"#
        return (try? NSRegularExpression(pattern: pattern))?
            .firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    private mutating func readClash(_ text: String, nested: Bool) throws {
        try YAMLResourceLimits.validate(text)
        let root: Node
        do {
            guard let parsed = try Yams.compose(yaml: text) else { throw WeaveMacError.message("订阅内容为空") }
            root = try ClashProviderDocument.expanded(parsed)
        } catch let error as WeaveMacError { throw error }
        catch { throw WeaveMacError.message("无法解析 YAML 订阅；请检查格式和重复配置键") }
        entries = try Self.list(root["proxies"])
        guard let providers = root["proxy-providers"], providers.tag != Tag(.null) else { return }
        guard !nested else { throw WeaveMacError.message("不支持循环或多层节点集合") }
        guard let mapping = providers.mapping else { throw WeaveMacError.message("订阅节点集合格式无效") }
        guard mapping.count <= Self.maxCollections else { throw WeaveMacError.message("订阅引用的节点集合过多") }
        for pair in mapping {
            let name = pair.key.string ?? "?"
            guard let fields = try? OverrideDocument.value(pair.value).fields, let rules = try? ProviderRules(fields) else {
                skipped.append(SkippedNode(name, .option))
                continue
            }
            switch fields.text("type")?.lowercased() {
            case "http":
                guard let address = fields.text("url") else { skipped.append(SkippedNode(name, .incomplete)); continue }
                let collection = Collection(name: name, address: address, headers: rules.headers)
                collections.append(collection)
                sources.append((rules, .collection(collection)))
            case "inline":
                sources.append((rules, .entries(try Self.list(pair.value["payload"]))))
            default:
                // `file` names a path on the machine the configuration was written for.
                skipped.append(SkippedNode(name, .option))
            }
        }
    }

    private static func list(_ node: Node?) throws -> [Node] {
        guard let node, node.tag != Tag(.null), node.string?.isEmpty != true else { return [] }
        guard let sequence = node.sequence else { throw WeaveMacError.message("Clash 订阅缺少有效的 proxies 节点列表") }
        return Array(sequence)
    }

    /// Every node of the subscription and its collections, ready to be stored.
    package func nodes(_ downloads: [Collection: Download] = [:]) throws -> Nodes {
        var all = entries
        var skipped = skipped
        var missing: [String] = []
        for (rules, source) in sources {
            var children: [Node]
            switch source {
            case let .entries(nodes): children = nodes
            case let .collection(collection):
                guard case let .text(text)? = downloads[collection] else { missing.append(collection.name); continue }
                do {
                    let child = try SubscriptionContent(text, account: nil, nested: true)
                    children = child.entries
                    skipped += child.skipped
                } catch {
                    missing.append(collection.name)
                    continue
                }
            }
            let named = children.map { (name: $0["name"]?.string ?? "", type: $0["type"]?.string ?? "") }
            let fixed = rules.values.pairs.map { ($0.0, OverrideDocument.node($0.1)) }
            all += rules.select(named).map { outcome in
                var node = children[outcome.index]
                guard node.mapping != nil, !named[outcome.index].name.isEmpty else { return node }
                for (key, value) in fixed { node[key] = value }
                node["name"] = Node(outcome.name, Tag(.str), .doubleQuoted)
                return node
            }
            guard all.count <= Self.maxNodes else { throw WeaveMacError.message("订阅节点数量超过限制") }
        }
        guard all.count <= Self.maxNodes else { throw WeaveMacError.message("订阅节点数量超过限制") }
        if !sources.isEmpty {
            // Collections often repeat the subscription's own nodes.
            var seen = Set<Node>()
            all = all.filter { $0.mapping == nil || seen.insert($0).inserted }
        }
        let admitted = ProviderSecurity.admit(all)
        skipped += admitted.skipped
        guard !admitted.names.isEmpty else {
            if !missing.isEmpty { throw WeaveMacError.message("节点集合下载失败，请检查网络后重试") }
            if skipped.isEmpty { throw WeaveMacError.message("订阅中没有可用节点") }
            throw WeaveMacError.message(skipped.allSatisfy { $0.reason == .incomplete || $0.reason == .malformed }
                ? "节点缺少有效的 name 或 type 字段" : "订阅中的节点都含有不支持的协议或选项")
        }
        let payload = try ProviderSecurity.serialize(admitted.proxies)
        guard payload.utf8.count <= ClashProviderDocument.maxPayloadBytes else {
            throw WeaveMacError.message("锚点展开后的订阅超过 5 MiB 限制")
        }
        return Nodes(payload: payload, names: admitted.names, skipped: skipped, missing: missing)
    }
}
