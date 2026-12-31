import Foundation

/// How a node held up over a few requests, in milliseconds. Lower is better.
package struct ExitScore: Equatable, Sendable {
    package static let maxSamples = 20
    /// Zero is a request that got no answer.
    package private(set) var samples: [UInt32] = []

    package init(_ samples: [UInt32] = []) { add(samples) }

    package mutating func add(_ more: [UInt32]) { samples = Array((samples + more).suffix(Self.maxSamples)) }

    /// The middle delay, plus twice what the slow answers add on average, plus 10 ms for every
    /// percent that never came back. A lost packet shows up as one of the last two.
    package var value: Double {
        let answered = samples.filter { $0 > 0 }.sorted()
        guard !answered.isEmpty else { return .infinity }
        let middle = Double(answered[answered.count / 2])
        let excess = answered.reduce(0) { $0 + max(0, Double($1) - middle) } / Double(answered.count)
        let lost = Double(samples.count - answered.count) / Double(samples.count)
        return middle + 2 * excess + 1000 * lost
    }

    /// The member to use. The current one stays unless another is clearly better, so a session does
    /// not hop between nodes that are about as good.
    package static func choose(_ scores: [String: ExitScore], current: String?) -> String? {
        guard let best = scores.filter({ $0.value.value.isFinite }).min(by: { ($0.value.value, $0.key) < ($1.value.value, $1.key) }) else { return nil }
        if let current, let held = scores[current]?.value, held.isFinite, held <= best.value.value + max(30, best.value.value * 0.15) { return current }
        return best.key
    }
}

/// The core picks the exit of an automatic group by one delay, which prefers a node that is quick but
/// drops packets. This asks the quickest few several times and fixes the group on the one that holds
/// up. When that node stops answering, the core falls back to its own choice until the next round.
package actor ExitQuality {
    private static let candidates = 4
    private var runtime: MacRuntime?
    private var loop: Task<Void, Never>?
    private var scores: [String: ExitScore] = [:]
    private var chosen: [Set<String>: String] = [:]
    private let first: Duration
    private let interval: Duration

    package init(first: Duration = .seconds(5), interval: Duration = .seconds(300)) {
        self.first = first
        self.interval = interval
    }

    /// Follows a session, or its new configuration after a reload, whose groups start out unfixed.
    package func follow(_ runtime: MacRuntime) async {
        self.runtime = runtime
        for (group, members) in runtime.delayGroups {
            if let node = chosen[Set(members)] { try? await CoreTelemetry(runtime: runtime).select(node, in: group) }
        }
        // New groups are looked at soon, not at the next turn of the old loop.
        if !runtime.delayGroups.values.allSatisfy({ chosen[Set($0)] != nil }) {
            loop?.cancel()
            loop = nil
        }
        guard loop == nil, !runtime.delayGroups.isEmpty, self.runtime != nil else { return }
        loop = Task { [weak self, first, interval] in
            var wait = first
            var seen: UInt64?
            while !Task.isCancelled {
                do { try await Task.sleep(for: wait, tolerance: wait / 5) } catch { return }
                guard let self else { return }
                let used = await self.transferred()
                // Nothing went through since the last round, so nobody needs a better exit.
                if let used, let seen, used < seen + 64 * 1024 { wait = interval; continue }
                let done = await self.round()
                if done { seen = await self.transferred() }
                wait = done ? interval : min(wait * 2, interval)
            }
        }
    }

    package func stop() {
        loop?.cancel()
        loop = nil
        runtime = nil
        scores = [:]
        chosen = [:]
    }

    /// The member fixed for a group with these members, for tests.
    package func choice(of members: [String]) -> String? { chosen[Set(members)] }

    private func transferred() async -> UInt64? {
        guard let runtime, let sample = try? await CoreTelemetry(runtime: runtime).traffic() else { return nil }
        return sample.totalUpload &+ sample.totalDownload
    }

    /// False when the core has not measured its nodes yet.
    private func round() async -> Bool {
        guard let runtime else { return true }
        let api = CoreTelemetry(runtime: runtime)
        guard let delays = try? await api.lastDelays() else { return false }
        var names: Set<String> = []
        var fields: [String: [String]] = [:]
        for (group, members) in runtime.delayGroups {
            let measured = members.filter { delays[$0] != nil }
            guard !measured.isEmpty else { return false }
            var field = measured.filter { delays[$0]! > 0 }.sorted { (delays[$0]!, $0) < (delays[$1]!, $1) }.prefix(Self.candidates).map(\.self)
            if let current = chosen[Set(members)], !field.contains(current) { field.append(current) }
            guard field.count > 1 else { continue }
            fields[group] = field
            names.formUnion(field)
        }
        // A node new to this gets a longer look.
        let fresh = await withTaskGroup(of: (String, [UInt32]).self) { group in
            for name in names {
                let count = scores[name] == nil ? 10 : 5
                group.addTask {
                    var samples: [UInt32] = []
                    for _ in 0..<count where !Task.isCancelled {
                        samples.append(await api.sample(name))
                        try? await Task.sleep(for: .milliseconds(200))
                    }
                    return (name, samples)
                }
            }
            var result: [String: [UInt32]] = [:]
            for await (name, samples) in group { result[name] = samples }
            return result
        }
        guard !Task.isCancelled, self.runtime != nil else { return true }
        // Everything timing out says the network is away, not the nodes.
        guard fresh.values.contains(where: { $0.contains { $0 > 0 } }) else { return true }
        for (name, samples) in fresh { scores[name, default: ExitScore()].add(samples) }
        // A reload meanwhile brought other groups; the next round measures those.
        guard self.runtime?.delayGroups == runtime.delayGroups else { return false }
        for (group, field) in fields {
            let members = Set(runtime.delayGroups[group] ?? [])
            let candidates = scores.filter { field.contains($0.key) }
            guard let node = ExitScore.choose(candidates, current: chosen[members]) else { continue }
            if (try? await api.select(node, in: group)) != nil { chosen[members] = node }
        }
        scores = scores.filter { names.contains($0.key) }
        return true
    }
}
