import Foundation
import WeaveImport
import Yams

/// The override's YAML, read with the same limits as a subscription and handed to the Foundation-only
/// checks. The app uses it to show what will apply, the service to apply it.
package enum OverrideDocument {
    package static func read(_ text: String) throws -> ConfigOverride {
        guard text.utf16.count <= ConfigOverride.maxBytes else { throw ConfigOverride.Problem("size") }
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return ConfigOverride() }
        try YAMLResourceLimits.validate(text)
        let root: NodeValue
        do {
            guard let parsed = try Yams.compose(yaml: text) else { return ConfigOverride() }
            root = try value(ClashProviderDocument.expanded(parsed))
        } catch let error as WeaveMacError { throw error }
        catch { throw ConfigOverride.Problem("YAML") }
        if root == .null { return ConfigOverride() }
        guard let fields = root.fields else { throw ConfigOverride.Problem("YAML") }
        return try ConfigOverride(fields) { (try? CoreConfiguration.resolver($0)) != nil }
    }

    /// One node of a subscription as the share link code reads it.
    package static func node(named name: String, in payload: String) throws -> Fields? {
        let document = try ClashProviderDocument(payload)
        guard let index = document.names.firstIndex(of: name), let proxies = document.proxies.sequence else { return nil }
        return try value(Array(proxies)[index]).fields
    }

    private static func value(_ node: Node) throws -> NodeValue {
        switch node {
        case .scalar(let scalar):
            // Quoting says "this is text", whatever it looks like.
            guard scalar.style == .plain || scalar.style == .any else { return .string(scalar.string) }
            if node.tag == Tag(.null) { return .null }
            if node.tag == Tag(.bool), let flag = node.bool { return .bool(flag) }
            if node.tag == Tag(.int), let number = node.int { return .int(number) }
            if node.tag == Tag(.float), let number = node.float { return .double(number) }
            return .string(scalar.string)
        case .sequence(let sequence):
            return .list(try sequence.map(value))
        case .mapping(let mapping):
            var fields = Fields()
            for pair in mapping {
                guard let key = pair.key.string else { throw ConfigOverride.Problem("YAML") }
                fields[key] = try value(pair.value)
            }
            return .map(fields)
        case .alias:
            throw ConfigOverride.Problem("YAML")
        }
    }

    static func node(_ value: NodeValue) -> Node {
        switch value {
        case .null: Node("null", Tag(.null))
        case let .bool(flag): Node(flag ? "true" : "false", Tag(.bool))
        case let .int(number): Node(String(number), Tag(.int))
        case let .double(number): Node(String(number), Tag(.float))
        // Quoted, so the core cannot read "true" or "01" as anything but text.
        case let .string(text): Node(text, Tag(.str), .doubleQuoted)
        case let .list(items): Node(items.map(node), Tag(.seq), .block)
        case let .map(fields): Node(fields.pairs.map { (Node($0.0, Tag(.str)), node($0.1)) }, Tag(.map), .block)
        }
    }
}
