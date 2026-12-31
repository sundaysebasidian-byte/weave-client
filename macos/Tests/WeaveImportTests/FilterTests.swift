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
