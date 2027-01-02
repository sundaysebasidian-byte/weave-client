import Combine
import CryptoKit
import Foundation
import Testing
@testable import WeaveMac

@Suite @MainActor
struct ContentPresentationTests {
    @Test func phasePriorityDoesNotRevealLockedOrUnopenedContent() {
        for locked in [false, true] {
            for loaded in [false, true] {
                for closed in [false, true] {
                    let state = ContentPresentation(locked: locked, language: .en, palette: .system,
                                                    libraryLoaded: loaded, closed: closed)
                    let expected: ContentPresentation.Phase = locked ? .locked :
                        !loaded ? .opening : closed ? .closed : .main
                    #expect(state.phase == expected)
                }
            }
        }
    }

    @Test func unrelatedLibraryErrorsPreferencesAndOcclusionStillReachTheirChildrenOnly() throws {
        let domain = "weave.tests.content-presentation.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: domain))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(domain)
        defer {
            defaults.removePersistentDomain(forName: domain)
            try? FileManager.default.removeItem(at: root)
        }
        let preferences = AppPreferences(defaults: defaults)
        let vault = SubscriptionVault(directory: root, keyStore: FixtureKey(), loadNow: false)
        let presence = WindowPresence()
        let gate = ContentPresentationModel(preferences: preferences, vault: vault, presence: presence)
        #expect(gate.value.phase == .opening)
        var shellEvents = 0
        var vaultEvents = 0
        var preferenceEvents = 0
        var windowEvents = 0
        let g = gate.objectWillChange.sink { shellEvents += 1 }
        let v = vault.objectWillChange.sink { vaultEvents += 1 }
        let p = preferences.objectWillChange.sink { preferenceEvents += 1 }
        let w = presence.objectWillChange.sink { windowEvents += 1 }
        defer { g.cancel(); v.cancel(); p.cancel(); w.cancel() }

        for index in 0..<32 {
            vault.lastError = "synthetic \(index)"
            preferences.updateHours = index
            presence.shown(index.isMultiple(of: 2))
        }
        #expect(vaultEvents == 32)
        #expect(preferenceEvents == 32)
        #expect(windowEvents == 31)
        #expect(shellEvents == 0)
        #expect(gate.value.phase == .opening)

        // Real fixture-only load with no Keychain or network; library children
        // get original errors/state, while the shell moves opening → main once.
        vault.load()
        #expect(vault.isLoaded)
        #expect(gate.value.phase == .main)
        #expect(shellEvents == 1)
        vault.lastError = nil
        #expect(shellEvents == 1)
        #expect(vaultEvents >= 34)
    }

    @Test func initialLockedLibraryNeverStartsInTheFullView() throws {
        let domain = "weave.tests.content-locked.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: domain))
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(domain)
        defer {
            defaults.removePersistentDomain(forName: domain)
            try? FileManager.default.removeItem(at: root)
        }
        defaults.set(true, forKey: "weave.macos.app-lock")
        let preferences = AppPreferences(defaults: defaults)
        let vault = SubscriptionVault(directory: root, keyStore: FixtureKey(), loadNow: false)
        let gate = ContentPresentationModel(preferences: preferences, vault: vault, presence: WindowPresence())
        #expect(gate.value.phase == .locked)
        vault.load()
        #expect(gate.value.libraryLoaded)
        #expect(gate.value.phase == .locked)
        // Existing actual lock and visibility witnesses are still the sole
        // native authorities. No fake authentication or unlock is used.
    }

    private struct FixtureKey: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(size: .bits256) }
    }
}
