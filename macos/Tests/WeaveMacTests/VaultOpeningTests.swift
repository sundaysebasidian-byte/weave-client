import CryptoKit
import Foundation
import LocalAuthentication
import Security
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

@Suite @MainActor struct ColdVaultAdmissionTests {
    private let keyBytes = Data(repeating: 7, count: 32)
    private var item: MacSubscription {
        MacSubscription(id: UUID(), name: "Cold fixture", source: "", payload: "proxies: []",
                        nodeCount: 0, updatedAt: Date(timeIntervalSince1970: 1))
    }

    private func fixture(_ directory: URL, values: [MacSubscription]) throws -> Data {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let data = try JSONEncoder().encode(values)
        let sealed = try AES.GCM.seal(data, using: SymmetricKey(data: keyBytes))
        let encrypted = try #require(sealed.combined)
        try encrypted.write(to: directory.appendingPathComponent("subscriptions.enc"))
        return encrypted
    }

    @Test(arguments: [errSecInteractionNotAllowed, errSecAuthFailed, errSecNotAvailable, errSecItemNotFound])
    func protectedUnavailableOrMissingKeyRejectsColdAndDoesNotCreateOrWrite(status: OSStatus) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let bytes = try fixture(directory, values: [item])
        var reads = 0
        var writes = 0
        var overrideReads = 0
        let store = KeychainSubscriptionKeyStore(read: { reads += 1; return (status, nil) },
                                                 insert: { _ in writes += 1; return errSecSuccess })
        #expect(LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                                  readOverride: { overrideReads += 1; return "" }) == nil)
        #expect(reads == 1 && writes == 0 && overrideReads == 0)
        #expect(try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc")) == bytes)
    }

    @Test func missingEmptyOrCorruptVaultDoesNotOpenColdOrCreateStorage() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        var reads = 0
        var writes = 0
        var overrideReads = 0
        let store = KeychainSubscriptionKeyStore(read: { reads += 1; return (errSecSuccess, self.keyBytes) },
                                                 insert: { _ in writes += 1; return errSecSuccess })
        func attempt() -> LightweightPreparedStartup? {
            LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                               readOverride: { overrideReads += 1; return "" })
        }
        #expect(attempt() == nil)
        #expect(reads == 0 && writes == 0 && overrideReads == 0)
        #expect(!FileManager.default.fileExists(atPath: directory.path))
        let empty = try fixture(directory, values: [])
        #expect(attempt() == nil)
        #expect(reads == 1 && writes == 0 && overrideReads == 0)
        #expect(try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc")) == empty)
        let corrupt = Data("not a sealed vault".utf8)
        try corrupt.write(to: directory.appendingPathComponent("subscriptions.enc"))
        #expect(attempt() == nil)
        #expect(writes == 0 && overrideReads == 0)
        #expect(try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc")) == corrupt)
    }

    @Test func admittedVaultAndOverrideAreUsedExactlyOnceWithoutSecondKeychainRead() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let subscription = item
        let bytes = try fixture(directory, values: [subscription])
        var reads = 0
        var writes = 0
        var overrideReads = 0
        let overrideText = String(decoding: try JSONEncoder().encode(OverrideSettings()), as: UTF8.self)
        let store = KeychainSubscriptionKeyStore(read: {
            reads += 1
            return reads == 1 ? (errSecSuccess, self.keyBytes) : (errSecInteractionNotAllowed, nil)
        }, insert: { _ in writes += 1; return errSecSuccess })
        let admitted = try #require(LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                                                       readOverride: { overrideReads += 1; return overrideText }))
        #expect(admitted.vault.isLoaded && !admitted.vault.isReadOnly)
        #expect(admitted.vault.subscriptions == [subscription] && admitted.overrideText == overrideText)
        admitted.vault.load()
        admitted.vault.load()
        #expect(reads == 1 && writes == 0 && overrideReads == 1)
        #expect(try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc")) == bytes)
    }

    @Test func overrideRefusalIsNotConvertedIntoDefaultSettings() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let bytes = try fixture(directory, values: [item])
        let store = KeychainSubscriptionKeyStore(read: { (errSecSuccess, self.keyBytes) },
                                                 insert: { _ in errSecInteractionNotAllowed })
        var reads = 0
        #expect(LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                                  readOverride: { reads += 1; return nil }) == nil)
        #expect(reads == 1)
        #expect(try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc")) == bytes)
        let absent = try #require(LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                                                     readOverride: { "" }))
        #expect(absent.overrideText.isEmpty)
    }

    @Test func corruptOverrideIsNotConfusedWithAbsence() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let bytes = try fixture(directory, values: [item])
        let store = KeychainSubscriptionKeyStore(read: { (errSecSuccess, self.keyBytes) },
                                                 insert: { _ in errSecInteractionNotAllowed })
        for definitelyInvalid in ["not-json", "null", "[]", "{", "{}", "{\"enabled\":\"not-a-bool\",\"text\":\"fixture\"}"] {
            #expect((try? JSONDecoder().decode(OverrideSettings.self, from: Data(definitelyInvalid.utf8))) == nil)
            #expect(LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                                        readOverride: { definitelyInvalid }) == nil)
        }
        #expect(LightweightPreparedStartup.prepare(directory: directory, keyStore: store,
                                                    readOverride: { "" }) != nil)
        #expect(try Data(contentsOf: directory.appendingPathComponent("subscriptions.enc")) == bytes)
    }

    @Test func lockedOrUnknownDefaultKeychainRefusesBeforeAnyItemRequest() {
        let usable = kSecUnlockStateStatus | kSecReadPermStatus
        #expect(ColdKeychainRead.readyForColdRead(result: errSecSuccess, flags: usable))
        #expect(!ColdKeychainRead.readyForColdRead(result: errSecSuccess, flags: kSecReadPermStatus))
        #expect(!ColdKeychainRead.readyForColdRead(result: errSecSuccess, flags: kSecUnlockStateStatus))
        #expect(!ColdKeychainRead.readyForColdRead(result: errSecAuthFailed, flags: usable))
        #expect(!ColdKeychainRead.readyForColdRead(result: errSecNotAvailable, flags: 0))
        var itemRequests = 0
        for state in [(errSecSuccess, kSecReadPermStatus), (errSecAuthFailed, usable)] {
            let reply = ColdKeychainRead.copy([kSecClass as String: kSecClassGenericPassword],
                                             defaultReady: { ColdKeychainRead.readyForColdRead(result: state.0, flags: state.1) }) { _ in
                itemRequests += 1
                return (errSecSuccess, Data(repeating: 7, count: 32))
            }
            #expect(reply.0 == errSecInteractionNotAllowed && reply.1 == nil)
        }
        #expect(itemRequests == 0)
    }

    @Test func noInteractionContextAndExactSecretStatusContract() {
        let identity: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: "synthetic-fixture"]
        var calls = 0
        let (status, _) = ColdKeychainRead.copy(identity, defaultReady: { true }) { query in
            calls += 1
            #expect((query[kSecUseAuthenticationContext as String] as? LAContext)?.interactionNotAllowed == true)
            #expect((query[kSecUseAuthenticationUI as String] as? String) == (kSecUseAuthenticationUIFail as String))
            #expect(query[kSecReturnData as String] as? Bool == true)
            #expect(query[kSecAttrAccount as String] as? String == "synthetic-fixture")
            return (errSecInteractionNotAllowed, nil)
        }
        #expect(calls == 1 && status == errSecInteractionNotAllowed)
        let secrets = SecretStore(service: "synthetic.cold-admission")
        for status in [errSecInteractionNotAllowed, errSecAuthFailed, errSecNotAvailable] {
            #expect(secrets.readForColdStartup("config", reader: { _ in (status, nil) }) == nil)
        }
        #expect(secrets.readForColdStartup("config", reader: { _ in (errSecItemNotFound, nil) }) == "")
        #expect(secrets.readForColdStartup("config", reader: { _ in (errSecItemNotFound, Data()) }) == nil)
        #expect(secrets.readForColdStartup("config", reader: { _ in (errSecSuccess, nil) }) == nil)
        #expect(secrets.readForColdStartup("config", reader: { _ in (errSecSuccess, Data()) }) == nil)
        #expect(secrets.readForColdStartup("config", reader: { _ in (errSecSuccess, Data([0xff, 0xfe])) }) == nil)
        let returned = secrets.readForColdStartup("config", reader: { query in
            #expect(query[kSecAttrService as String] as? String == "synthetic.cold-admission")
            #expect(query[kSecAttrAccount as String] as? String == "config")
            return (errSecSuccess, Data("fixture".utf8))
        })
        #expect(returned == "fixture")
    }
}
