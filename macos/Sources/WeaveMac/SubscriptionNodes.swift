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

    /// One strict document, one exact set of local exclusions. Do not resolve
    /// display labels for identifier-only filters, or dialer ancestry when
    /// nothing was excluded; neither can change the offered set.
    private static func exclusions(_ document: ClashProviderDocument, options: SubscriptionOptions) throws -> Set<String> {
        var excluded = options.mergeDuplicates ? try document.duplicates() : []
        let needsLabel = !options.hiddenWords.isEmpty || options.maxMultiplier != nil
        for name in document.names {
            if options.hidden.contains(name) { excluded.insert(name); continue }
            guard needsLabel, !excluded.contains(name) else { continue }
            let label = options.aliases[name] ?? ClashNodeNames.display(name)
            if NodeFilter.hides(label, words: options.hiddenWords) ||
                options.maxMultiplier.map({ limit in (NodeFilter.multiplier(label) ?? 0) > limit }) == true {
                excluded.insert(name)
            }
        }
        // No excluded relay can be recovered when nothing was excluded.
        guard !excluded.isEmpty else { return excluded }
        let dialers = document.dialers
        var offered = document.names.filter { !excluded.contains($0) }
        while let name = offered.popLast() {
            if let dialer = dialers[name], excluded.remove(dialer) != nil { offered.append(dialer) }
        }
        return excluded
    }

    static func effective(_ subscription: MacSubscription) throws -> MacSubscription {
        let options = subscription.settings
        guard hasFilters(options) else {
            return subscription
        }
        let document = try ClashProviderDocument(subscription.payload)
        let excluded = try exclusions(document, options: options)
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
        let options = subscription.settings
        guard hasFilters(options) else { return ClashNodeNames.parse(subscription.payload) }
        guard let document = try? ClashProviderDocument(subscription.payload),
              let excluded = try? exclusions(document, options: options) else { return [] }
        // A no-op filter previously parsed this very same validated payload a
        // second time. Reuse its ordered names, not unvalidated string scanning.
        guard !excluded.isEmpty else { return document.names }
        guard excluded.count < document.names.count,
              let payload = try? document.sanitized(excluding: excluded) else { return [] }
        // A changed provider must still pass the old serialization AND strict
        // full re-parse (including the expanded-payload resource limits).
        return ClashNodeNames.parse(payload)
    }
}
