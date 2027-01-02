import CryptoKit
import Foundation
import Testing
@testable import WeaveMac

@Suite("Subscription payload fingerprint")
struct SubscriptionPayloadFingerprintTests {
    private let prefix = Data("existing node-filter fingerprint\n".utf8)

    private func original(_ text: String) -> SHA256.Digest {
        var digest = SHA256()
        digest.update(data: prefix)
        digest.update(data: Data(text.utf8))
        return digest.finalize()
    }

    @Test func exactUTF8AndBoundedChunkedFallback() {
        let values = ["", "plain ASCII", "订阅 🧵", "é", "e\u{301}",
                      String(repeating: "abcd🚀", count: 30_000)]
        for value in values {
            var direct = SHA256(), chunked = SHA256()
            direct.update(data: prefix)
            chunked.update(data: prefix)
            let work = SubscriptionPayloadFingerprint.update(&direct, utf8Of: value)
            let fallback = SubscriptionPayloadFingerprint.updateChunked(&chunked, bytes: AnySequence(value.utf8))
            let directResult = direct.finalize()
            let chunkedResult = chunked.finalize()
            let expected = original(value)
            #expect(directResult == expected)
            #expect(chunkedResult == expected)
            #expect(work.payloadBytes == value.utf8.count)
            #expect(fallback.payloadBytes == value.utf8.count)
            #expect(fallback.peakLogicalScratchBytes <= SubscriptionPayloadFingerprint.maximumScratchBytes)
            #expect(!fallback.borrowedContiguousStorage)
        }
        #expect(original("é") != original("e\u{301}"))
    }

    @Test func actualMaxSizedContiguousWorkEliminatesExplicitFullPayloadCopy() {
        // The existing import bound is 5 MiB. No real subscription or network.
        let value = String(repeating: "x", count: 5 * 1024 * 1024)
        #expect(value.isContiguousUTF8)
        let old = original(value)
        var digest = SHA256()
        digest.update(data: prefix)
        let result = SubscriptionPayloadFingerprint.update(&digest, utf8Of: value)
        let new = digest.finalize()
        #expect(new == old)
        #expect(result.borrowedContiguousStorage)
        #expect(result.payloadBytes == 5 * 1024 * 1024)
        #expect(result.peakLogicalScratchBytes == 0)
        // This is explicit source-path byte staging, not process RSS or speed.
        print("WEAVE_PAYLOAD_FINGERPRINT payload_bytes=\(result.payloadBytes) old_explicit_data_bytes=\(value.utf8.count) new_logical_scratch_bytes=\(result.peakLogicalScratchBytes) digest_equal=true")
    }
}
