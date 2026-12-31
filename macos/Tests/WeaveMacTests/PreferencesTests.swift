import Combine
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
