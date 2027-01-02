import AppKit
import CryptoKit
import Foundation
import SwiftUI
import Testing
import WeaveCoreRuntime
@testable import WeaveMac

/// The real windows and menus, without the app around them.
@Suite("Windows and menus", .serialized) @MainActor
struct AppShellTests {
    @Test func aClosedWindowLeavesNothingBehind() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let presence = WindowPresence(closeReliefDelay: .milliseconds(10), closeReliefAction: {}, closeArtworkAction: {})
        let windows = AppWindows(model: fixture.model, presence: presence)
        for page in [MacDestination.connection, .subscriptions, .settings] {
            weak var window: NSWindow?
            weak var tree: NSView?
            windows.navigation.destination = page
            windows.openMain()
            try autoreleasepool {
                window = try #require(windows.main)
                tree = window?.contentView
            }
            #expect(window?.contentMinSize == NSSize(width: 900, height: 620))
            for _ in 0..<100 where presence.mainWindow == nil { try await Task.sleep(for: .milliseconds(20)) }
            autoreleasepool { window?.contentView?.layoutSubtreeIfNeeded() }
            #expect(window?.contentMinSize == NSSize(width: 900, height: 620))
            #expect(presence.mainWindow === window && !presence.closed)
            autoreleasepool { window?.close() }
            #expect(presence.closed && windows.main == nil)
            for _ in 0..<150 where window != nil || tree != nil { try await Task.sleep(for: .milliseconds(20)) }
            #expect(tree == nil, "\(page): the view tree outlived its window")
            #expect(windows.navigation.destination == page)
            presence.shown(true)
        }
    }

    @Test func theNextWindowIsNotHiddenByTheOneBeforeIt() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let presence = WindowPresence(closeReliefDelay: .milliseconds(10), closeReliefAction: {}, closeArtworkAction: {})
        let windows = AppWindows(model: fixture.model, presence: presence)
        presence.openWith { windows.openMain() }
        presence.open()
        for _ in 0..<8 {
            for _ in 0..<100 where presence.mainWindow == nil { try await Task.sleep(for: .milliseconds(10)) }
            let first = try #require(windows.main)
            first.close()
            presence.open()
            let second = try #require(windows.main)
            #expect(second !== first)
            for _ in 0..<100 where presence.mainWindow !== second { try await Task.sleep(for: .milliseconds(10)) }
            #expect(!presence.closed && presence.visible && presence.mainWindow === second)
        }
        presence.open()
        let kept = windows.main
        presence.open()
        #expect(windows.main === kept)
        windows.main?.close()
    }

    @Test func theMenuSaysWhatCanBeDoneNow() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model
        func titles() -> [String] { StatusItemController.rows(model, windows: nil, presence: WindowPresence()).map(\.title) }
        let rows = titles()
        #expect(rows.first == "Weave · " + L("未连接"))
        #expect(rows.contains(L("连接")) && rows.contains(L("分流模式")) && rows.contains(L("迷你窗口")))
        #expect(rows.suffix(2) == [L("打开 Weave"), L("退出 Weave")])
        model.updateRouting { $0.mode = .global }
        let modes = StatusItemController.rows(model, windows: nil, presence: WindowPresence()).compactMap { row -> [Bool]? in
            guard case let .submenu(title, rows) = row, title == L("分流模式") else { return nil }
            return rows.map { if case let .choice(_, chosen, _) = $0 { chosen } else { false } }
        }
        #expect(modes == [RoutingSettings.Mode.allCases.map { $0 == .global }])
        fixture.defaults.set(true, forKey: "weave.macos.app-lock")
        let locked = AppModel(vault: fixture.vault, core: MihomoController(systemProxy: fixture.proxy), defaults: fixture.defaults)
        #expect(StatusItemController.rows(locked, windows: nil, presence: WindowPresence()).map(\.title)
                == ["Weave · " + L("Weave 已上锁"), L("打开 Weave"), L("退出 Weave")])
    }

    @Test func anOpenMenuKeepsItsRowsWhileTheirTextChanges() throws {
        let menu = NSMenu()
        var ran: [String] = []
        menu.show([.text("a"), .separator, .action("run") { ran.append("first") }, .submenu("more", [.choice("x", chosen: false) {}])])
        let before = menu.items
        menu.show([.text("b"), .separator, .action("go", enabled: false) { ran.append("second") }, .submenu("more", [.choice("x", chosen: true) {}])])
        #expect(zip(before, menu.items).allSatisfy { $0 === $1 })
        #expect(menu.items.map(\.title) == ["b", "", "go", "more"])
        #expect(!menu.items[2].isEnabled && menu.items[3].submenu?.items.first?.state == .on)
        let item = menu.items[2]
        _ = (item.target as? NSObject)?.perform(item.action)
        #expect(ran == ["second"])
        menu.show([.text("only")])
        #expect(menu.items.count == 1)
    }

    @MainActor private final class Fixture {
        let model: AppModel
        let vault: SubscriptionVault
        let defaults: UserDefaults
        let proxy: SystemProxyManager
        private let suite: String
        private let folder: URL

        init() async throws {
            _ = NSApplication.shared
            let suite = "weave.tests.shell.\(UUID())"
            self.suite = suite
            folder = FileManager.default.temporaryDirectory.appendingPathComponent(suite)
            defaults = try #require(UserDefaults(suiteName: suite))
            defaults.set(true, forKey: "weave.macos.permission-guide")
            vault = SubscriptionVault(directory: folder, keyStore: MemoryKey())
            try await vault.importTransfer([TransferSubscription(name: "示例订阅", source: "https://example.invalid/sub",
                payload: "proxies: [{name: '香港 01', type: http, server: example.invalid, port: 9}]")])
            proxy = SystemProxyManager(transactionURL: folder.appendingPathComponent("proxy.json"), runCommand: { _, _ in
                throw WeaveMacError.message("No system commands expected")
            })
            model = AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
            for _ in 0..<100 where model.nodeCacheLoading || model.core.state == .stopping { try await Task.sleep(for: .milliseconds(20)) }
        }

        func close() {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: folder)
        }
    }

    private struct MemoryKey: SubscriptionKeyStore {
        func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(data: Data(repeating: 7, count: 32)) }
    }
}
