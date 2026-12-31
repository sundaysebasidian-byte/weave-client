import Foundation
import WeaveCoreRuntime
import WeaveImport

/// The nodes a subscription offers once the user's local choices are applied.
enum SubscriptionNodes {
    static func effective(_ subscription: MacSubscription) throws -> MacSubscription {
        let options = subscription.settings
        guard !options.hidden.isEmpty || !options.hiddenWords.isEmpty || options.maxMultiplier != nil || options.mergeDuplicates else {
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
