import Foundation
import WeaveCoreRuntime
import WeaveImport

/// The nodes a subscription offers once the user's local choices are applied.
enum SubscriptionNodes {
    /// Never pass the unfiltered original to a route when a secondary provider has no usable nodes.
    /// RoutingBuilder must reject any active reference to the missing provider.
    static func forConnection(_ subscriptions: [MacSubscription], selected: UUID) throws -> [MacSubscription] {
        try subscriptions.compactMap { value in
            if value.id == selected { return try effective(value) }
            return try? effective(value)
        }
    }

    static func hasFilters(_ options: SubscriptionOptions) -> Bool {
        !options.hidden.isEmpty || !options.hiddenWords.isEmpty || options.maxMultiplier != nil || options.mergeDuplicates
    }

    static func effective(_ subscription: MacSubscription) throws -> MacSubscription {
        let options = subscription.settings
        guard hasFilters(options) else {
            return subscription
        }
        let document = try ClashProviderDocument(subscription.payload)
        var excluded = options.mergeDuplicates ? try document.duplicates() : []
        for name in document.names {
            let label = options.aliases[name] ?? ClashNodeNames.display(name)
            if options.hidden.contains(name) || NodeFilter.hides(label, words: options.hiddenWords) ||
                options.maxMultiplier.map({ limit in (NodeFilter.multiplier(label) ?? 0) > limit }) == true {
                excluded.insert(name)
            }
        }
        // A filtered relay stays while a node that is offered dials through it.
        let dialers = document.dialers
        var offered = document.names.filter { !excluded.contains($0) }
        while let name = offered.popLast() {
            if let dialer = dialers[name], excluded.remove(dialer) != nil { offered.append(dialer) }
        }
        guard !excluded.isEmpty else { return subscription }
        guard excluded.count < document.names.count else {
            throw WeaveMacError.message("过滤后没有可用节点，请调整这个订阅的过滤设置")
        }
        var result = subscription
        result.payload = try document.sanitized(excluding: excluded)
        result.nodeCount = document.names.count - excluded.count
        return result
    }

    /// The node names to offer; an unreadable or fully hidden subscription offers none.
    static func names(_ subscription: MacSubscription) -> [String] {
        guard let filtered = try? effective(subscription) else { return [] }
        return ClashNodeNames.parse(filtered.payload)
    }
}
