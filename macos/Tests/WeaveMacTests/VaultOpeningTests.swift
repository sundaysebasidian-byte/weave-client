import CryptoKit
import Foundation
import Testing
@testable import WeaveMac

@Suite @MainActor struct VaultOpeningTests {
    private final class CountingKey: SubscriptionKeyStore {
        var reads = 0
        let key = SymmetricKey(size: .bits256)
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey {
            reads += 1
            return key
        }
    }

    /// The keychain can wait on a password prompt, so nothing reads it until the window is up.
    @Test func theKeyIsReadOnlyWhenTheLibraryIsOpened() {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let keys = CountingKey()
        let vault = SubscriptionVault(directory: directory, keyStore: keys, loadNow: false)
        #expect(keys.reads == 0 && !vault.isLoaded && vault.isReadOnly)
        vault.load()
        vault.load()
        #expect(keys.reads == 1 && vault.isLoaded && !vault.isReadOnly)
    }
}
