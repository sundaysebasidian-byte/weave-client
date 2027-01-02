import Foundation

/// Keeps the current page and explicitly pinned pages; each hidden page has its own
/// absolute monotonic expiry. Navigating elsewhere cannot postpone an older expiry.
struct PageResidence<Item: Hashable> {
    private let pinned: Set<Item>
    private let interval: Duration
    private(set) var opened: Set<Item> = []
    private var current: Item?
    private var deadlines: [Item: ContinuousClock.Instant] = [:]

    init(pinned: Set<Item>, interval: Duration) {
        self.pinned = pinned
        self.interval = interval
    }

    var nextDeadline: ContinuousClock.Instant? { deadlines.values.min() }

    /// Visit before expiry so revisiting precisely at a deadline retains the live page.
    @discardableResult
    mutating func visit(_ item: Item, at now: ContinuousClock.Instant) -> Set<Item> {
        if current != item {
            if let previous = current, !pinned.contains(previous) {
                deadlines[previous] = now.advanced(by: interval)
            }
            current = item
            opened.insert(item)
            deadlines.removeValue(forKey: item)
        }
        let expired = Set(deadlines.compactMap { $0.value <= now ? $0.key : nil })
        for item in expired { deadlines.removeValue(forKey: item) }
        opened.subtract(expired)
        return expired
    }
}
