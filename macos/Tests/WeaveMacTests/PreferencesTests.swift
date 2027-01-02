import Combine
import CryptoKit
import Foundation
import Testing
@testable import WeaveMac

@Suite @MainActor struct PreferencesTests {
    @Test func menuOnlyStartupRequiresExplicitConsentAndAVisibleWayBack() throws {
        let name = "weave.tests.preferences.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let preferences = AppPreferences(defaults: defaults)
        #expect(!preferences.canStartInMenu)
        preferences.startInMenu = true
        #expect(!preferences.canStartInMenu)
        preferences.permissionGuideShown = true
        #expect(AppPreferences(defaults: defaults).canStartInMenu)
        defaults.set(true, forKey: "weave.macos.app-lock")
        #expect(!AppPreferences(defaults: defaults).canStartInMenu)
        preferences.setMenuBar(false)
        preferences.setMenuBar(true)
        #expect(!preferences.startInMenu)
    }

    /// SwiftUI writes the menu bar binding back while it updates the menu bar. Publishing an
    /// unchanged value redraws the app, which writes it again, until the stack overflows.
    @Test func theMenuBarWritingItsOwnValueBackChangesNothing() throws {
        let name = "weave.tests.preferences.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let preferences = AppPreferences(defaults: defaults)
        var published = 0
        let watch = preferences.objectWillChange.sink { published += 1 }
        defer { watch.cancel() }

        preferences.setMenuBar(preferences.menuBar)
        #expect(published == 0)
        preferences.setMenuBar(false)
        preferences.setMenuBar(false)
        #expect(published == 1)
        #expect(!AppPreferences(defaults: defaults).menuBar)
    }
}

@Suite @MainActor struct LightweightStartupTests {
    private let buildA = String(repeating: "a", count: 64)
    private let buildB = String(repeating: "b", count: 64)
    @Test func coldStartIsExplicitSupportedAndReachable() throws {
        let name = "weave.tests.lightweight.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        defaults.set(true, forKey: "weave.macos.start-in-menu")
        defaults.set(true, forKey: "weave.macos.permission-guide")
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        let preferences = AppPreferences(defaults: defaults)
        preferences.setLightweightStartup(true)
        #expect(preferences.lightweightStartup)
        #expect(AppPreferences(defaults: defaults).lightweightStartup)
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        preferences.qualifyLightweightStartup(healthyLibrary: true, binaryIdentity: { buildA })
        #expect(LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        defaults.set(true, forKey: "weave.macos.app-lock")
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        defaults.set(false, forKey: "weave.macos.app-lock")
        preferences.setMenuBar(false)
        #expect(!preferences.lightweightStartup)
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        preferences.setLightweightStartup(true)
        #expect(!preferences.lightweightStartup)
        preferences.setMenuBar(true)
        #expect(!preferences.lightweightStartup)
    }

    @Test func firstNewBinaryUsesOrdinaryStartupAndDoesNotClearOptIn() throws {
        let name = "weave.tests.lightweight.update.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set(true, forKey: "weave.macos.permission-guide")
        let preferences = AppPreferences(defaults: defaults)
        preferences.setLightweightStartup(true)
        var calls = 0
        preferences.qualifyLightweightStartup(healthyLibrary: false, binaryIdentity: { calls += 1; return buildA })
        #expect(calls == 0)
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        preferences.qualifyLightweightStartup(healthyLibrary: true, binaryIdentity: { buildA })
        #expect(LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildB }))
        #expect(preferences.lightweightStartup)
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { nil }))
        preferences.qualifyLightweightStartup(healthyLibrary: false, binaryIdentity: { buildB })
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildB }))
        preferences.qualifyLightweightStartup(healthyLibrary: true, binaryIdentity: { buildB })
        #expect(LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildB }))
        preferences.setLightweightStartup(false)
        #expect(defaults.object(forKey: LightweightLaunchPolicy.qualifiedBinaryKey) == nil)
    }

    @Test func binaryFingerprintUsesActualBytesAndRejectsMissingOrEmpty() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        #expect(LightweightLaunchPolicy.fingerprintBinary(at: nil) == nil)
        #expect(LightweightLaunchPolicy.fingerprintBinary(at: file) == nil)
        try Data().write(to: file)
        #expect(LightweightLaunchPolicy.fingerprintBinary(at: file) == nil)
        try Data("abc".utf8).write(to: file)
        #expect(LightweightLaunchPolicy.fingerprintBinary(at: file) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        try Data("abcd".utf8).write(to: file)
        #expect(LightweightLaunchPolicy.fingerprintBinary(at: file) != "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        #expect(!LightweightLaunchPolicy.validIdentity("invalid"))
        // Longer than one buffer, and ending inside one.
        let long = Data((0..<200_001).map { UInt8(truncatingIfNeeded: $0 &* 31) })
        try long.write(to: file)
        #expect(LightweightLaunchPolicy.fingerprintBinary(at: file) == SHA256.hash(data: long).map { String(format: "%02x", $0) }.joined())
    }

    @Test func recoveryDoesNotMistakeAnUnreadableOrEmptyVaultForSuccess() {
        for loaded in [false, true] {
            for readOnly in [false, true] {
                for hasSubscriptions in [false, true] {
                    #expect(LightweightLaunchPolicy.needsFullInterface(
                        loaded: loaded, readOnly: readOnly, hasSubscriptions: hasSubscriptions
                    ) == !(loaded && !readOnly && hasSubscriptions))
                }
            }
        }
    }

    @Test func launchSafetyCannotBeOverriddenByStalePreferences() throws {
        let name = "weave.tests.lightweight.stale.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set(true, forKey: LightweightLaunchPolicy.preferenceKey)
        let beforeGuide = AppPreferences(defaults: defaults)
        #expect(!beforeGuide.canEnableLightweightStartup)
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        defaults.set(true, forKey: "weave.macos.permission-guide")
        defaults.set(false, forKey: "weave.macos.menu-bar")
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        defaults.set(true, forKey: "weave.macos.menu-bar")
        defaults.set(true, forKey: "weave.macos.app-lock")
        #expect(!LightweightLaunchPolicy.useColdStartup(defaults: defaults, binaryIdentity: { buildA }))
        #expect(!AppPreferences(defaults: defaults).canEnableLightweightStartup)
    }
}
