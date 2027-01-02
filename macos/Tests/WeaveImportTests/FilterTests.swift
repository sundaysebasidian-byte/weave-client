import Foundation
import Testing
@testable import WeaveImport

@Test func multiplierNeedsOneExplicitMarker() {
    #expect(NodeFilter.multiplier("香港 x2") == 2)
    #expect(NodeFilter.multiplier("日本 0.5倍") == 0.5)
    #expect(NodeFilter.multiplier("US 3×") == 3)
    #expect(NodeFilter.multiplier("US x2 x3") == nil)
    #expect(NodeFilter.multiplier("Xeon 4090") == nil)
    #expect(NodeFilter.multiplier("v1.2x") == nil)
}

@Test func hiddenWordsIgnoreCaseAndSplitOnBothCommas() {
    #expect(NodeFilter.words("剩余, 官网，Expire\n剩余") == ["剩余", "官网", "Expire"])
    #expect(NodeFilter.hides("EXPIRE: 2027", words: ["expire"]))
    #expect(!NodeFilter.hides("Tokyo", words: ["expire"]))
}

@Test func usageHeaderAcceptsDecimalsAndIgnoresJunk() {
    let usage = SubscriptionUsage(header: "upload=455727941; download=6174315083; total=1073741824000; expire=1671815872")
    #expect(usage?.used == 6630043024)
    #expect(usage?.expire == 1671815872)
    #expect(SubscriptionUsage(header: "upload=1.5e3; download=x; total=")?.upload == 1500)
    #expect(SubscriptionUsage(header: "nothing here") == nil)
    #expect(SubscriptionUsage.updateHours(header: " 24 ") == 24)
    #expect(SubscriptionUsage.updateHours(header: "0") == nil)
}


private func referenceMultiplier(_ name: String) -> Double? {
        // An ASCII word or a decimal fragment beside the number is usually a model or a version.
        let number = #"([0-9]{1,5}(?:\.[0-9]{1,4})?)"#
        let pattern = "(?<![A-Za-z0-9.])(?:\(number)\\s*[xX×倍]|[xX×]\\s*\(number))(?![A-Za-z0-9.])"
        guard name.contains(where: { "xX×倍".contains($0) }),
              let expression = try? NSRegularExpression(pattern: pattern) else { return nil }
        var value: Double?
        for match in expression.matches(in: name, range: NSRange(name.startIndex..., in: name)) {
            let range = match.range(at: 1).location != NSNotFound ? match.range(at: 1) : match.range(at: 2)
            guard let text = Range(range, in: name), let next = Double(name[text]), next > 0,
                  value == nil || value == next else { return nil }
            value = next
        }
        return value
    }

@Test func realRepeatedMultiplierGrammarRemainsExact() async {
    let forms = ["香港 x2", "x1.5 Tokyo", "日本 0.5倍", "US 3×", "x2 x3",
                 "v1.2x", "Xeon 4090", "普通标签", "x0", "🇭🇰 2X"]
    let inputs = (0..<5_000).map { forms[$0 % forms.count] + " " + String($0) }
    let expected = inputs.map(referenceMultiplier)
    let actual = await withTaskGroup(of: (Int, [Double?]).self) { group in
        for start in stride(from: 0, to: inputs.count, by: 1_250) {
            let batch = Array(inputs[start..<min(start+1_250, inputs.count)])
            group.addTask { (start, batch.map(NodeFilter.multiplier)) }
        }
        var results: [(Int, [Double?])] = []
        for await batch in group { results.append(batch) }
        return results.sorted { $0.0 < $1.0 }.flatMap { $0.1 }
    }
    #expect(actual == expected)
    print("WEAVE_LABEL_MULTIPLIER native_labels=5000 parallel_batches=4 exact_legacy=true")
}
