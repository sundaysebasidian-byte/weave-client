import AppKit
import CryptoKit
import Foundation
import SwiftUI
import Testing
@testable import WeaveMac

@MainActor
struct PresentationLifetimeTests {
    @Test func launchPolicyDoesNotLetStoredCompactHideFirstLaunch() {
        for compact in [false, true] {
            for hide in [false, true] {
                #expect(PresentationLifetime.startup(compact: compact, guideShown: false, startInMenu: hide) == .full)
                let expected: PresentationLifetime.Startup = compact ? .compact : (hide ? .menu : .full)
                #expect(PresentationLifetime.startup(compact: compact, guideShown: true, startInMenu: hide) == expected)
                #expect(PresentationLifetime.hasStatusItem(compact: compact, preference: hide) == (compact || hide))
            }
        }
    }

    @Test func modalOrUnavailableLibraryNeverRetiresTheActiveWindow() {
        for mainBusy in [false, true] {
            for miniBusy in [false, true] {
                for ready in [false, true] {
                    #expect(PresentationLifetime.mayReleaseWindows(mainBusy: mainBusy, miniBusy: miniBusy,
                                libraryReady: ready) == (ready && !mainBusy && !miniBusy))
                }
            }
        }
    }

    @Test func compactPreferenceNeverChangesTheOrdinaryMenuOrConnectionPreferences() {
        let name = "Weave.PresentationLifetimeTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set(false, forKey: "weave.macos.menu-bar")
        defaults.set(true, forKey: "weave.macos.connect-at-launch")
        let preferences = AppPreferences(defaults: defaults)
        #expect(!preferences.compactMode)
        preferences.setCompactMode(true)
        #expect(preferences.compactMode && preferences.connectAtLaunch && !preferences.menuBar)
        let reopened = AppPreferences(defaults: defaults)
        #expect(reopened.compactMode && reopened.connectAtLaunch && !reopened.menuBar)
        reopened.setCompactMode(false)
        #expect(!AppPreferences(defaults: defaults).compactMode)
    }

    @Test func actualAppKitWindowRetiresItsHostingControllerAndView() {
        // Native AppKit/SwiftUI objects, not a mock count or a hidden window.
        let window = NSWindow(contentViewController: NSHostingController(rootView: Text("retirement")))
        window.isReleasedWhenClosed = false
        #expect(window.contentViewController != nil && window.contentView != nil)
        PresentationLifetime.retireWindowContents(window)
        #expect(window.contentViewController == nil)
        #expect(window.contentView == nil)
    }

    @Test func semanticPaletteReusesIdentityAndResolvesEveryOriginalRole() throws {
        for palette in WeavePalette.allCases {
            for role in WeaveColorRole.allCases {
                let color = WeaveDynamicColors.color(for: palette, role: role)
                #expect(color === WeaveDynamicColors.color(for: palette, role: role))
                for dark in [false, true] {
                    let appearance = try #require(NSAppearance(named: dark ? .darkAqua : .aqua))
                    let expected = palette.colors(dark: dark)[keyPath: role.key]
                    var resolved: NSColor?
                    appearance.performAsCurrentDrawingAppearance {
                        resolved = color.usingColorSpace(.sRGB)
                    }
                    let actual = try #require(resolved)
                    #expect(abs(actual.redComponent - CGFloat(expected >> 16 & 0xFF) / 255) < 0.0001)
                    #expect(abs(actual.greenComponent - CGFloat(expected >> 8 & 0xFF) / 255) < 0.0001)
                    #expect(abs(actual.blueComponent - CGFloat(expected & 0xFF) / 255) < 0.0001)
                    #expect(actual.alphaComponent == 1)
                }
            }
        }
    }

    @Test func appIconsReuseOneImageAndDiscardBoundedLruAndHiddenPageContents() {
        var loaded: [String] = []
        let cache = ApplicationRuleIconCache { path in
            loaded.append(path)
            return NSImage(size: NSSize(width: 24, height: 24))
        }
        let first = cache.image(for: "synthetic-app-0")
        for i in 1..<32 { _ = cache.image(for: "synthetic-app-\(i)") }
        #expect(loaded.count == 32 && cache.count == 32)
        for _ in 0..<100 { #expect(cache.image(for: "synthetic-app-0") === first) }
        #expect(loaded.count == 32)
        _ = cache.image(for: "synthetic-app-32")
        #expect(cache.count == 32 && cache.image(for: "synthetic-app-0") === first)
        #expect(loaded.count == 33)
        _ = cache.image(for: "synthetic-app-1")
        #expect(loaded.count == 34 && cache.count == 32)
        cache.clear()
        #expect(cache.count == 0)
        #expect(cache.image(for: "synthetic-app-0") !== first)
        #expect(loaded.count == 35 && cache.count == 1)
    }

    @Test func trackingNativeStatusMenuReflectsCurrentConnectionAndDisabledReason() {
        let action = NSMenuItem(), note = NSMenuItem(), reason = NSMenuItem()
        func check(_ core: MacConnectionState, _ latency: ExitLatency, _ expected: String,
                   _ enabled: Bool, _ expectedNote: Bool, _ expectedReason: Bool) {
            let result = ConnectionPresentation(state: core, latency: latency, preparing: false,
                ownsSession: core.isConnected || core == .starting, managerBusy: false,
                locked: false, vaultLoaded: true, coreAvailable: true, nodeCacheLoading: false,
                hasSubscription: true, selectionIssue: nil)
            PresentationLifetime.updateMenuPresentation(result, power: action, note: note, reason: reason)
            #expect(action.title == L(expected) && action.isEnabled == enabled)
            #expect(note.isHidden == !expectedNote && reason.isHidden == !expectedReason)
        }
        check(.starting, .unknown, "取消连接", true, false, false)
        check(.localProxy, .failed, "断开", true, true, false)
        check(.tun, .milliseconds(34), "断开", true, false, false)
        check(.stopping, .unknown, "连接", false, false, true)
        check(.stopped, .unknown, "连接", true, false, false)
    }

    @Test func statusTrackingRemovesStaleTrafficAndShowsBlockAndUpdateOutcome() {
        let rate = NSMenuItem(), exit = NSMenuItem(), latency = NSMenuItem(), reconnect = NSMenuItem()
        let timer = NSMenuItem(), date = NSMenuItem(), changed = NSMenuItem(), block = NSMenuItem(), unblock = NSMenuItem()
        func render(connected: Bool, needs: Bool, allowed: Bool, blocking: Bool) {
            PresentationLifetime.updateConnectedRows(connected: connected, reconnectNeeded: needs,
                canReconnect: allowed, rate: "owned-rate", exit: "owned-exit", scheduled: "18:00", blocking: blocking,
                rateRow: rate, exitRow: exit, latencyRow: latency, reconnectRow: reconnect,
                timerRow: timer, timerDateRow: date, changedRow: changed, blockRow: block, unblockRow: unblock)
        }
        render(connected: true, needs: false, allowed: true, blocking: false)
        #expect(rate.title == "owned-rate" && exit.title == "owned-exit")
        #expect(!rate.isHidden && !exit.isHidden && !latency.isHidden && reconnect.isEnabled && !timer.isHidden)
        #expect(changed.isHidden && block.isHidden && unblock.isHidden)
        render(connected: true, needs: true, allowed: false, blocking: false)
        #expect(exit.isHidden && exit.title.isEmpty && !reconnect.isEnabled && !changed.isHidden)
        render(connected: false, needs: true, allowed: false, blocking: true)
        #expect(rate.isHidden && rate.title.isEmpty && latency.isHidden && !latency.isEnabled)
        #expect(reconnect.isHidden && timer.isHidden && date.isHidden && changed.isHidden)
        #expect(!block.isHidden && !unblock.isHidden && unblock.isEnabled)
        render(connected: true, needs: false, allowed: true, blocking: false)
        #expect(block.isHidden && unblock.isHidden && !unblock.isEnabled && reconnect.isEnabled)
        let action = NSMenuItem(), detail = NSMenuItem()
        PresentationLifetime.updateVersionRows(.checking, action: action, detail: detail)
        #expect(!action.isEnabled && detail.isHidden)
        PresentationLifetime.updateVersionRows(.upToDate, action: action, detail: detail)
        #expect(action.isEnabled && detail.title == L("已是最新版本") && !detail.isHidden)
        let reason = String(repeating: "x", count: 120) + "\nfull"
        PresentationLifetime.updateVersionRows(.failed(reason), action: action, detail: detail)
        #expect(action.isEnabled && detail.title.count == 101 && detail.toolTip == reason)
        PresentationLifetime.updateVersionRows(.ready("0.4.5"), action: action, detail: detail)
        #expect(action.isEnabled && action.title.hasSuffix("0.4.5") && detail.isHidden && detail.toolTip == nil)
    }

    private final class ReliefProbe: @unchecked Sendable {
        private let lock = NSLock()
        private var calls = 0
        private var mainThreadCalls = 0
        func record() {
            lock.withLock {
                calls += 1
                if Thread.isMainThread { mainThreadCalls += 1 }
            }
        }
        func snapshot() -> (Int, Int) { lock.withLock { (calls, mainThreadCalls) } }
    }

    @Test func coldPresenceHasNoWindowAndReliefIsCoalescedOffTheUIActor() async {
        let presence = WindowPresence()
        presence.startWithoutWindow()
        #expect(presence.closed && !presence.visible && presence.mainWindow == nil)
        presence.shown(true)
        #expect(!presence.closed && presence.visible)

        let probe = ReliefProbe()
        let relief = DeferredMemoryRelief(delay: .milliseconds(1), perform: { probe.record() })
        for _ in 0..<20 { relief.schedule() }
        #expect(probe.snapshot().0 == 0)
        await relief.waitForCurrent()
        #expect(probe.snapshot().0 == 1 && probe.snapshot().1 == 0)
        relief.schedule()
        await relief.waitForCurrent()
        #expect(probe.snapshot().0 == 2 && probe.snapshot().1 == 0)
    }

    private struct FixtureKey: SubscriptionKeyStore {
        let key = SymmetricKey(size: .bits256)
        nonisolated func loadKey(createIfMissing: Bool) throws -> SymmetricKey { key }
    }

    @Test func presentationLoadRetainsAuthenticatedVaultReadOnlyOnInvalidFile() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("weave-presentation-" + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let original = Data("not an authenticated subscription vault".utf8)
        let file = directory.appendingPathComponent("subscriptions.enc")
        try original.write(to: file)
        let vault = SubscriptionVault(directory: directory, keyStore: FixtureKey(), loadNow: false)
        #expect(!vault.isLoaded && vault.isReadOnly)
        await vault.loadForPresentation()
        #expect(vault.isLoaded && vault.isReadOnly)
        #expect(vault.subscriptions.isEmpty && vault.lastError != nil)
        #expect(try Data(contentsOf: file) == original)
        await vault.loadForPresentation()
        #expect(try Data(contentsOf: file) == original)
    }

    @Test func presentationLabelsAreAvailableInEveryExistingLanguage() {
        let labels = ["精简模式","进入精简模式","释放主界面，保持连接；请先保存正在编辑的内容","请结束编辑或退出全屏，再进入精简模式。"]
        for label in labels {
            for language in WeaveLanguage.allCases where language != .zhHans {
                #expect(Localization.translate(label, to: language) != label)
            }
        }
    }
}
