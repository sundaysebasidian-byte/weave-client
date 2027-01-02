import AppKit
import Foundation
import Testing
@testable import WeaveMac

@Suite("Page-owned QR image cache")
@MainActor
struct QRCodeImageCacheTests {
    @Test func oneImageForRepeatedBodyRequestsAndNoStaleValue() {
        var calls = 0
        let store = QRCodeImageCache { value in
            calls += 1
            return value == "invalid" ? nil : NSImage(size: NSSize(width: 8, height: 8))
        }
        let value = "synthetic-test-value"
        let image = store.image(for: value)
        #expect(image != nil)
        for _ in 0..<99 {
            #expect(store.image(for: value) === image)
        }
        #expect(calls == 1)
        let next = store.image(for: "new-synthetic-value")
        #expect(next != nil && next !== image)
        #expect(calls == 2)
        #expect(store.image(for: "invalid") == nil)
        #expect(store.image(for: "invalid") == nil)
        #expect(calls == 4) // A failed generator must not cache absence.
        store.clear()
        let restored = store.image(for: value)
        #expect(restored != nil && restored !== image)
        #expect(calls == 5)
    }

    @Test func canonicallyEquivalentStringsAreDistinctQrBytes() {
        var calls = 0
        let store = QRCodeImageCache { _ in
            calls += 1
            return NSImage(size: NSSize(width: 8, height: 8))
        }
        let first = store.image(for: "é")
        let second = store.image(for: "e\u{301}")
        #expect(first != nil && second != nil && first !== second)
        #expect(calls == 2)
    }

    @Test func realNativeQRCodeUsesSameGeneratorAndRecoversAfterClear() throws {
        let synthetic = "offline-synthetic-qr-12345"
        var generations = 0
        let store = QRCodeImageCache { value in
            generations += 1
            return QRCodeView.generate(value)
        }
        let original = try #require(QRCodeView.generate(synthetic))
        let cached = try #require(store.image(for: synthetic))
        #expect(cached.size == original.size && cached.size.width > 0 && cached.size.height > 0)
        for _ in 0..<99 {
            #expect(store.image(for: synthetic) === cached)
        }
        #expect(generations == 1)
        store.clear()
        let again = try #require(store.image(for: synthetic))
        #expect(again !== cached && again.size == original.size)
        #expect(generations == 2)
        print("WEAVE_QR_CACHE real_native_requests=100 generation_calls=1 cleared_generation_calls=2")
    }
}
