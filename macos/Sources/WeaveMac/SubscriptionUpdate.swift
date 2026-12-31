import WeaveCoreRuntime
import Foundation

struct SavedConnectionSelection: Codable {
    var subscriptionID: UUID?
    var nodeNames: [String: String] = [:]

    func node(for id: UUID?) -> String? { id.flatMap { nodeNames[$0.uuidString] } }
}

/// Built off the UI thread. Validation and comparison use the same parsed provider.
/// Only the sanitized document is eligible for a single, atomic vault commit.
struct AutomaticRefresh: Sendable {
    let original: MacSubscription
    let payload: String
    let count: Int
    let offered: [String]
    let protectedChanged: Bool

    init(original: MacSubscription, payload: String, protected: Set<String>) throws {
        self.original = original
        let document = try ClashProviderDocument(payload)
        self.payload = try document.sanitized()
        count = document.names.count
        if SubscriptionNodes.hasFilters(original.settings) {
            var candidate = original
            candidate.payload = self.payload
            offered = SubscriptionNodes.names(candidate)
        } else {
            offered = document.names
        }
        if protected.isEmpty || self.payload.utf8.elementsEqual(original.payload.utf8) {
            protectedChanged = false
        } else {
            protectedChanged = try !document.preserves(protected, from: ClashProviderDocument(original.payload))
        }
    }
}

struct PendingSubscriptionUpdate: Identifiable, Sendable {
    let original: MacSubscription
    let source: String
    let payload: String
    let nodes: [String]
    let added: [String]
    let removed: [String]
    var id: UUID { original.id }

    init(original: MacSubscription, source: String, payload: String) throws {
        self.original = original
        self.source = source
        let document = try ClashProviderDocument(payload)
        self.payload = try document.sanitized()
        nodes = document.names
        let previous = Set(ClashNodeNames.parse(original.payload))
        let current = Set(nodes)
        added = current.subtracting(previous).sorted()
        removed = previous.subtracting(current).sorted()
    }
}
