import WeaveCoreRuntime
import AppKit
import Combine
import CryptoKit
import Foundation
import Testing
@testable import WeaveMac

@Suite("Subscription selection and staged refresh") @MainActor
struct SubscriptionSelectionTests {

    @Test func homeObservationIgnoresUnrelatedModelPulsesAndKeepsRelevantInputs() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        try await settle(model)
        let home = HomeModelObservation(model: model)
        #expect(home.model === model)
        var homeEvents = 0, allEvents = 0
        let h = home.objectWillChange.sink { homeEvents += 1 }
        let a = model.objectWillChange.sink { allEvents += 1 }
        defer { h.cancel(); a.cancel() }

        // Actual AppModel publishers, no import/connection or device action.
        for index in 0..<64 {
            model.importLink = "fixture-\(index)"
            model.transferBusy = index.isMultiple(of: 2)
        }
        #expect(allEvents == 128)
        #expect(homeEvents == 0)

        let second = fixture.vault.subscriptions[1]
        model.selectSubscription(second.id)
        #expect(homeEvents > 0)
        #expect(home.model.selectedSubscriptionID == second.id)
        var previous = homeEvents
        model.selectNode("Beta")
        #expect(homeEvents > previous)
        #expect(home.model.selectedNodeName == "Beta")
        previous = homeEvents
        model.updateRouting { $0.mode = .global }
        #expect(homeEvents > previous)
        #expect(home.model.routing.mode == .global)
        previous = homeEvents
        model.tunEnabled.toggle() // pure fixture publisher; do not start or modify a network session.
        #expect(homeEvents > previous)
        #expect(home.model.tunEnabled == model.tunEnabled)

        // A real library publication changes the selected subscription's
        // label immediately; a subsequent real filter updates the node cache.
        previous = homeEvents
        try fixture.vault.modify(second.id) { $0.name = "Renamed fixture" }
        #expect(homeEvents > previous)
        #expect(home.model.selectedSubscription?.name == "Renamed fixture")
        previous = homeEvents
        try fixture.vault.modify(second.id) {
            var options = $0.settings
            options.aliases["Beta"] = "Hidden fixture"
            options.hiddenWords = ["Hidden fixture"]
            $0.options = options
        }
        try await settle(model)
        #expect(homeEvents > previous)
        #expect(home.model.selectedNodes.isEmpty)

        // Preserve the first direct core will-change signal. This is a pure
        // publisher witness, not a real connection or a claim about traffic.
        previous = homeEvents
        model.core.objectWillChange.send()
        #expect(homeEvents == previous + 1)
        // Exit latency remains an independent direct ConnectionView observer.
        previous = homeEvents
        model.core.live.exit.latency = .measuring
        #expect(homeEvents == previous)
        await model.shutdown()
    }
    @Test func homeLibraryProjectionKeepsEveryRelevantHomePublication() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        try await settle(model)
        let first = fixture.vault.subscriptions[0]
        let second = fixture.vault.subscriptions[1]
        let home = HomeModelObservation(model: model)
        #expect(home.library.selectedSubscriptionID == first.id)
        var libraryEvents = 0, homeEvents = 0, legacyEvents = 0, subscriptionEvents = 0
        let observation = home.$library.dropFirst().sink { _ in libraryEvents += 1 }
        let homeObservation = home.objectWillChange.sink { homeEvents += 1 }
        let subscriptionObservation = model.$subscriptions.dropFirst().sink { _ in subscriptionEvents += 1 }
        // Exact original HomeModelObservation inputs: compare the complete
        // old event stream, not an assertion that could pass from another
        // cache publisher while the subscription delivery itself is lost.
        func changed<P: Publisher>(_ values: P) -> AnyPublisher<Void, Never> where P.Failure == Never {
            values.dropFirst().map { _ in () }.eraseToAnyPublisher()
        }
        let legacy = Publishers.MergeMany([
            changed(model.$subscriptions), changed(model.$selectedSubscriptionID),
            changed(model.$selectedNodeName), changed(model.$selectedNodes),
            changed(model.$tunEnabled), changed(model.$nodeCacheLoading),
            changed(model.$routing), changed(model.preparingConnectionPublisher),
            changed(model.preferences.$locked), model.core.objectWillChange.eraseToAnyPublisher()
        ]).sink { _ in legacyEvents += 1 }
        defer { observation.cancel(); homeObservation.cancel(); subscriptionObservation.cancel(); legacy.cancel() }

        // The real vault update validates a changed synthetic payload. Its
        // library summary remains equal (same ID/name/count/aliases), but the
        // original subscription delivery must still invalidate Home exactly.
        let initial = home.library
        try await fixture.vault.update(original: first, name: first.name, source: first.source,
                                       payload: Self.payload("Replacement"))
        #expect(model.selectedSubscription?.payload != first.payload)
        #expect(home.library == initial)
        #expect(subscriptionEvents == 1)
        #expect(libraryEvents == 0)
        #expect(homeEvents == legacyEvents)
        #expect(homeEvents > 0)
        try await settle(model)
        #expect(model.selectedNodes == ["Replacement"])
        #expect(homeEvents == legacyEvents)

        // A successful vault write with no Home display-field change.
        try fixture.vault.modify(first.id) {
            $0.checkedAt = Date(timeIntervalSince1970: 123)
            $0.previous = $0.payload
            $0.updateNote = "synthetic bookkeeping"
        }
        #expect(libraryEvents == 0)
        #expect(subscriptionEvents == 2)
        #expect(homeEvents == legacyEvents)
        try fixture.vault.modify(second.id) {
            var options = $0.settings
            options.aliases["Beta"] = "External alias"
            $0.options = options
        }
        try await settle(model)
        #expect(libraryEvents == 0)
        #expect(home.library.selectedAliases.isEmpty)
        #expect(subscriptionEvents == 3)
        #expect(homeEvents == legacyEvents)

        model.selectSubscription(second.id)
        #expect(libraryEvents == 1)
        #expect(home.library.selectedSubscriptionID == second.id)
        #expect(home.library.label("Beta") == "External alias")
        #expect(homeEvents == legacyEvents)
        try fixture.vault.modify(second.id) {
            $0.name = "Renamed fixture"
            $0.nodeCount = 2
        }
        #expect(libraryEvents == 2)
        #expect(home.library.subscription?.name == "Renamed fixture")
        #expect(home.library.subscription?.nodeCount == 2)
        #expect(homeEvents == legacyEvents)

        try fixture.vault.modify(second.id) {
            var options = $0.settings
            options.aliases["Beta"] = "Selected alias"
            $0.options = options
        }
        #expect(libraryEvents == 3)
        #expect(home.library.label("Beta") == "Selected alias")
        #expect(homeEvents == legacyEvents)
        try await settle(model)
        #expect(libraryEvents == 3)

        fixture.vault.remove(second)
        #expect(libraryEvents == 4)
        #expect(home.library.selectedSubscriptionID == second.id)
        #expect(home.library.subscription == nil)
        #expect(home.library.selectedAliases.isEmpty)
        #expect(home.library.subscriptions.map(\.id) == [first.id])
        #expect(homeEvents == legacyEvents)
        try await settle(model)
        #expect(homeEvents == legacyEvents)
        await model.shutdown()
    }

    @Test func mainPageGraphReceivesDirectModalChangesButNotUnrelatedModelPulses() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let modals = MainModalPresentation(model: model)
        var shellEvents = 0
        var modelEvents = 0
        let shell = modals.objectWillChange.sink { shellEvents += 1 }
        let direct = model.objectWillChange.sink { modelEvents += 1 }
        defer { shell.cancel(); direct.cancel() }
        #expect(modals.readyVersion == nil)
        for index in 0..<64 {
            model.importLink = "fixture-\(index)"
            model.transferBusy = index.isMultiple(of: 2)
        }
        #expect(modelEvents == 128)
        #expect(shellEvents == 0)

        // Distinct preview payloads can have the SAME identity (subscription ID).
        // Every real publication must invalidate the original model-backed sheet.
        let original = fixture.vault.subscriptions[0]
        let first = try PendingSubscriptionUpdate(original: original, source: original.source,
                                                  payload: Self.payload("First"))
        let second = try PendingSubscriptionUpdate(original: original, source: original.source,
                                                   payload: Self.payload("Second"))
        #expect(first.id == second.id)
        model.pendingSubscriptionUpdate = first
        #expect(shellEvents == 1)
        #expect(model.pendingSubscriptionUpdate?.nodes == ["First"])
        model.pendingSubscriptionUpdate = second
        #expect(shellEvents == 2)
        #expect(model.pendingSubscriptionUpdate?.nodes == ["Second"])
        model.pendingSubscriptionUpdate = nil
        #expect(shellEvents == 3)

        let account = AccountRequest(fetched: DirectSubscriptionImporter.inline("fixture-only"),
                                     name: "fixture", options: SubscriptionOptions())
        model.accountRequest = account
        #expect(shellEvents == 4)
        #expect(model.accountRequest?.id == account.id)
        model.accountRequest = nil
        #expect(shellEvents == 5)
        #expect(modals.readyVersion == nil)
    }

    @Test func mainModalProjectionUpdatesOnlyActualReadyVersionAndDirectModalEvents() {
        let pending = PassthroughSubject<Void, Never>()
        let account = PassthroughSubject<Void, Never>()
        let states = CurrentValueSubject<AppUpdater.State, Never>(.ready("1.2.3"))
        let modals = MainModalPresentation(initialState: states.value,
            pendingChanges: pending.eraseToAnyPublisher(), accountChanges: account.eraseToAnyPublisher(),
            updateStates: states.eraseToAnyPublisher())
        #expect(modals.readyVersion == "1.2.3")
        var events = 0
        let observation = modals.objectWillChange.sink { events += 1 }
        defer { observation.cancel() }
        states.send(.ready("1.2.3"))
        #expect(events == 0)
        states.send(.checking)
        #expect(events == 1)
        #expect(modals.readyVersion == nil)
        let irrelevant: [AppUpdater.State] = [.idle, .upToDate, .downloading("2.0.0"), .available("2.0.0"), .failed("fixture")]
        for state in irrelevant {
            states.send(state)
        }
        #expect(events == 1)
        states.send(.ready("2.0.0"))
        #expect(events == 2)
        #expect(modals.readyVersion == "2.0.0")
        pending.send(())
        account.send(())
        #expect(events == 4)
        #expect(modals.readyVersion == "2.0.0")
        states.send(.ready("2.0.1"))
        #expect(events == 5)
        #expect(modals.readyVersion == "2.0.1")
    }

    @Test func alwaysResidentStatusIgnoresUnrelatedModelAndInvisibleLatencyChanges() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let exit = model.core.live.exit
        let menu = MenuBarLabelModel(model: model, exit: exit)
        var changes = 0
        var direct = 0
        var preparing: [Bool] = []
        let w = menu.objectWillChange.sink { changes += 1 }
        let d = model.objectWillChange.sink { direct += 1 }
        let p = model.preparingConnectionPublisher.sink { preparing.append($0) }
        defer { w.cancel(); d.cancel(); p.cancel() }
        #expect(model.core.state == .stopped)
        #expect(preparing == [false])
        let initial = menu.presentation

        for index in 0..<64 {
            model.importLink = "fixture-\(index)"
            model.transferBusy = index.isMultiple(of: 2)
        }
        #expect(direct == 128)
        #expect(menu.presentation == initial)
        #expect(changes == 0)
        #expect(preparing == [false])
        exit.latency = .measuring
        exit.latency = .milliseconds(180)
        // A stopped status displays the same headline regardless of exit delay.
        #expect(menu.presentation == initial)
        #expect(changes == 0)

        let original = Localization.current
        let prior = model.preferences.language
        defer {
            model.preferences.language = prior
            Localization.current = original
        }
        let language: WeaveLanguage = prior == .ar ? .en : .ar
        model.preferences.language = language
        #expect(menu.presentation.language == language)
        #expect(changes == 1)
        model.preferences.language = language
        #expect(changes == 1)
        #expect(preparing == [false])
    }

    @Test func sceneOwnerKeepsChildEventsWithoutRebuildingScenesForModelChurn() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let scene = AppSceneModel(model: model)
        #expect(scene.model === model)
        #expect(scene.preferences == .current(model.preferences))
        var sceneEvents = 0
        var childEvents = 0
        let sceneWatch = scene.objectWillChange.sink { sceneEvents += 1 }
        let childWatch = model.objectWillChange.sink { childEvents += 1 }
        defer { sceneWatch.cancel(); childWatch.cancel() }

        // Real AppModel publishers that used to invalidate the owning Scene as well.
        // No import, connection, network request or keychain access occurs here.
        for index in 0..<64 {
            model.importLink = "fixture-\(index)"
            model.importConfirmationCode = "code-\(index)"
            model.transferBusy = index.isMultiple(of: 2)
        }
        #expect(childEvents == 192)
        #expect(sceneEvents == 0)

        model.preferences.updateHours = 6
        model.preferences.updateHours = 12
        #expect(childEvents == 194)
        #expect(sceneEvents == 0)

        // The real menu predicate must still update exactly once, and repeated
        // bindings must not publish identical snapshots.
        let savedMenu = model.preferences.menuBar
        model.preferences.setMenuBar(!savedMenu)
        #expect(scene.preferences.menuBar == !savedMenu)
        #expect(sceneEvents == 1)
        model.preferences.setMenuBar(!savedMenu)
        #expect(sceneEvents == 1)
        model.preferences.setMenuBar(savedMenu)
        #expect(scene.preferences.menuBar == savedMenu)
        #expect(sceneEvents == 2)
        #expect(childEvents == 196)

        // Language and palette are scene-level presentation preferences. Keep
        // their real global side effects within this synchronous main-actor segment.
        let originalLanguage = model.preferences.language
        let originalPalette = model.preferences.palette
        let globalLanguage = Localization.current
        let globalPalette = WeavePalette.current
        let appearance = NSApplication.shared.appearance
        defer {
            model.preferences.language = originalLanguage
            model.preferences.palette = originalPalette
            Localization.current = globalLanguage
            WeavePalette.current = globalPalette
            NSApplication.shared.appearance = appearance
        }
        let language: WeaveLanguage = originalLanguage == .ar ? .en : .ar
        model.preferences.language = language
        #expect(scene.preferences.language == language)
        #expect(sceneEvents == 3)
        model.preferences.language = language
        #expect(sceneEvents == 3)

        let palette: WeavePalette = originalPalette == .sunrise ? .waterLilies : .sunrise
        model.preferences.palette = palette
        #expect(scene.preferences.palette == palette)
        #expect(sceneEvents == 4)
        model.preferences.palette = palette
        #expect(sceneEvents == 4)

        let snapshot = scene.preferences
        #expect(snapshot != ScenePreferenceSnapshot(language: snapshot.language, palette: snapshot.palette,
            menuBar: snapshot.menuBar, appLock: !snapshot.appLock))
    }

    @Test func aliasesInvalidateFilteredNodesEvenWhenTheNumberOfAliasesIsUnchanged() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let id = fixture.vault.subscriptions[0].id
        try fixture.vault.modify(id) {
            var options = $0.settings
            options.aliases["Alpha"] = "Shown"
            options.hiddenWords = ["Filtered"]
            $0.options = options
        }
        try await settle(model)
        #expect(model.nodes(of: id) == ["Alpha"])
        try fixture.vault.modify(id) { $0.options?.aliases["Alpha"] = "Filtered" }
        try await settle(model)
        #expect(model.nodes(of: id).isEmpty)
    }

    @Test func automaticReviewIncludesRelaysAndRejectsStaleCommits() async throws {
        let original = MacSubscription(id: UUID(), name: "Test", source: "local", payload: """
        proxies:
        - {name: relay, type: socks5, server: relay.invalid, port: 1080}
        - {name: exit, type: socks5, server: example.invalid, port: 1081, dialer-proxy: relay}
        - {name: other, type: socks5, server: other.invalid, port: 1082}
        """, nodeCount: 3, updatedAt: Date())
        let changed = original.payload.replacingOccurrences(of: "relay.invalid", with: "changed.invalid")
        #expect(try AutomaticRefresh(original: original, payload: changed, protected: ["exit"]).protectedChanged)
        #expect(try !AutomaticRefresh(original: original, payload: changed, protected: ["other"]).protectedChanged)
        let fixture = try await Fixture()
        defer { fixture.close() }
        let sub = fixture.vault.subscriptions[0]
        let update = try AutomaticRefresh(original: sub, payload: payload("Beta"), protected: [])
        try fixture.vault.applyAutomatic(update, usage: nil, hours: 12)
        #expect(fixture.vault.subscriptions[0].previous == sub.payload)
        #expect(throws: (any Error).self) { try fixture.vault.applyAutomatic(update, usage: nil, hours: 24) }
        #expect(fixture.vault.subscriptions[0].serverHours == 12)
    }

    @Test func unattendedRefreshPreservesFixedAndRoutedNodes() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        try await settle(model)
        let sub = fixture.vault.subscriptions[0]
        model.selectNode("Alpha")
        #expect(model.reviewReason(for: sub, source: sub.source, rawCount: 1, offered: ["Beta"]) != nil)
        #expect(model.reviewReason(for: sub, source: sub.source, rawCount: 1, offered: ["Alpha"]) == nil)
        #expect(model.reviewReason(for: sub, source: "https://changed.invalid", rawCount: 1, offered: ["Alpha"]) != nil)
        model.selectNode(nil)
        model.updateRouting { $0.apps = [AppRule(path: "/Maps.app", name: "Maps", exit: .node(sub.id, "Alpha"))] }
        #expect(model.reviewReason(for: sub, source: sub.source, rawCount: 1, offered: ["Beta"]) != nil)
        await model.shutdown()
        model.connect()
        #expect(!model.preparingConnection)
    }

    @Test func manualFilteredSelectionRemainsProtectedAndGroupDeletionCannotRetargetDefault() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        try await settle(model)
        let alpha = fixture.vault.subscriptions[0]
        let beta = fixture.vault.subscriptions[1]
        let fixed = NodeRef(subscription: beta.id, node: "Beta")
        let group = CustomGroup(name: "Fixed", strategy: .manual,
            filter: .init(subscription: beta.id), selected: fixed)
        model.selectSubscription(alpha.id)
        model.selectNode(nil)
        model.saveGroup(group)
        model.setMainGroup(group.id)
        #expect(model.selectionIssue == nil)
        #expect(model.reviewReason(for: beta, source: beta.source, rawCount: 1, offered: ["Other"]) != nil)
        #expect(model.reviewReason(for: beta, source: beta.source, rawCount: 1, offered: ["Beta"]) == nil)
        model.removeGroup(group.id)
        #expect(model.routing.mainGroup == group.id)
        #expect(model.routing.groups.contains { $0.id == group.id })
        var gone = group
        gone.selected = NodeRef(subscription: beta.id, node: "Missing")
        model.saveGroup(gone)
        #expect(model.exitMissing(.group(group.id)))
        #expect(model.selectionIssue != nil)
        model.setMainGroup(nil)
        model.updateRouting { $0.rules = [LocalRule(kind: .domain, value: "example.com", exit: .group(group.id))] }
        model.removeGroup(group.id)
        #expect(model.routing.groups.contains { $0.id == group.id })
        model.updateRouting { $0.rules = [] }
        model.removeGroup(group.id)
        #expect(!model.routing.groups.contains { $0.id == group.id })
        await model.shutdown()
    }

    @Test func selectedSubscriptionAndFixedNodeSurviveRestart() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        try await settle(model)
        let second = fixture.vault.subscriptions[1]
        model.selectSubscription(second.id)
        model.selectNode("Beta")
        let restored = fixture.model()
        try await settle(restored)
        #expect(restored.selectedSubscriptionID == second.id)
        #expect(restored.selectedNodeName == "Beta")
        #expect(restored.selectedNodes == ["Beta"])
    }

    @Test func cacheCompletionUsesLatestSelection() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        // Change selection while the initial cache task is suspended.
        model.selectSubscription(fixture.vault.subscriptions[1].id)
        try await settle(model)
        #expect(model.selectedNodes == ["Beta"])
    }

    @Test func removedFixedNodeIsNotSilentlyChangedToAutomatic() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        try await settle(model)
        model.selectNode("Alpha")
        let original = fixture.vault.subscriptions[0]
        try await fixture.vault.update(original: original, name: original.name, source: original.source, payload: payload("Replacement"))
        try await settle(model)
        #expect(model.selectedNodeName == "Alpha")
        #expect(model.selectionIssue != nil)
        model.selectNode(nil)
        #expect(model.selectionIssue == nil)
    }

    @Test func refreshPreviewDoesNotWriteUntilApplied() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let original = fixture.vault.subscriptions[0]
        try await model.stageSubscriptionUpdate(original, imported: imported("Replacement"))
        #expect(fixture.vault.subscriptions[0] == original)
        #expect(model.pendingSubscriptionUpdate?.added == ["Replacement"])
        #expect(model.pendingSubscriptionUpdate?.removed == ["Alpha"])
        await model.applyPendingSubscriptionUpdate()
        #expect(ClashNodeNames.parse(fixture.vault.subscriptions[0].payload) == ["Replacement"])
        #expect(model.pendingSubscriptionUpdate == nil)
        try await settle(model)
    }

    @Test func identicalRefreshSkipsReviewAndLeavesTheVaultUntouched() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let original = fixture.vault.subscriptions[0]
        let file = fixture.directory.appendingPathComponent("subscriptions.enc")
        let savedBytes = try Data(contentsOf: file)

        try await model.stageSubscriptionUpdate(original, imported: .init(
            suggestedName: "Ignored import label", source: original.source, payload: payload("Alpha")
        ))

        #expect(model.pendingSubscriptionUpdate == nil)
        #expect(model.directImportMessage.contains("没有变化"))
        #expect(fixture.vault.subscriptions[0] == original)
        #expect(try Data(contentsOf: file) == savedBytes)
        try await settle(model)
    }

    @Test func sameNodeNamesStillRequireReviewWhenConnectionParametersChange() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let original = fixture.vault.subscriptions[0]
        let newPayload = original.payload.replacingOccurrences(of: "example.invalid", with: "changed.invalid")

        try await model.stageSubscriptionUpdate(original, imported: .init(
            suggestedName: original.name, source: original.source, payload: newPayload
        ))

        let pending = try #require(model.pendingSubscriptionUpdate)
        #expect(pending.added.isEmpty && pending.removed.isEmpty)
        #expect(pending.payload.contains("changed.invalid"))
        #expect(fixture.vault.subscriptions[0] == original)
        try await settle(model)
    }

    @Test func concurrentEditInvalidatesRefreshPreview() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let original = fixture.vault.subscriptions[0]
        try await model.stageSubscriptionUpdate(original, imported: imported("Downloaded"))
        try await fixture.vault.update(original: original, name: "Edited", source: original.source, payload: payload("Manual"))
        await model.applyPendingSubscriptionUpdate()
        #expect(fixture.vault.subscriptions[0].name == "Edited")
        #expect(ClashNodeNames.parse(fixture.vault.subscriptions[0].payload) == ["Manual"])
        #expect(model.directImportMessage.contains("已被修改"))
        try await settle(model)
    }

    @Test func staleEditorCannotOverwriteANewerSavedVersion() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let opened = fixture.vault.subscriptions[0]
        let savedFirst = await model.updateSubscription(
            original: opened, name: "First save", source: opened.source, payload: payload("First")
        )
        try #require(savedFirst)
        let latest = fixture.vault.subscriptions[0]
        let file = fixture.directory.appendingPathComponent("subscriptions.enc")
        let savedBytes = try Data(contentsOf: file)

        let savedStale = await model.updateSubscription(
            original: opened, name: "Stale save", source: opened.source, payload: payload("Stale")
        )
        #expect(!savedStale)
        #expect(model.directImportMessage.contains("已被修改"))
        #expect(fixture.vault.subscriptions[0] == latest)
        #expect(try Data(contentsOf: file) == savedBytes)

        let savedReopened = await model.updateSubscription(
            original: latest, name: "Reopened", source: latest.source, payload: payload("Reopened")
        )
        #expect(savedReopened)
        #expect(fixture.vault.subscriptions[0].name == "Reopened")
        try await settle(model)
    }

    @Test func editorCannotRecreateASubscriptionRemovedAfterOpening() async throws {
        let fixture = try await Fixture()
        defer { fixture.close() }
        let model = fixture.model()
        let opened = fixture.vault.subscriptions[0]
        fixture.vault.remove(opened)

        let saved = await model.updateSubscription(
            original: opened, name: "Removed", source: opened.source, payload: payload("Removed")
        )
        #expect(!saved)
        #expect(model.directImportMessage.contains("移除"))
        #expect(fixture.vault.subscriptions.map(\.name) == ["Beta"])
        try await settle(model)
    }

    private func settle(_ model: AppModel) async throws {
        for _ in 0..<1_000 {
            if !model.nodeCacheLoading && model.core.state != .stopping { return }
            try await Task.sleep(for: .milliseconds(1))
        }
        Issue.record("Subscription cache did not finish")
    }

    private func imported(_ name: String) -> ImportedSubscriptionPayload {
        .init(suggestedName: "Test", source: "https://example.invalid/sub", payload: payload(name))
    }

    private func payload(_ name: String) -> String { Self.payload(name) }
    private static func payload(_ name: String) -> String {
        "proxies:\n  - name: '\(name)'\n    type: socks5\n    server: example.invalid\n    port: 1080\n"
    }

    @MainActor private struct Fixture {
        let directory: URL
        let defaultsName = "WeaveTests.\(UUID())"
        let defaults: UserDefaults
        let vault: SubscriptionVault
        init() async throws {
            directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defaults = UserDefaults(suiteName: defaultsName)!
            vault = SubscriptionVault(directory: directory, keyStore: Key())
            try await vault.importTransfer(["Alpha", "Beta"].map {
                TransferSubscription(name: $0, source: "file://fixture", payload: SubscriptionSelectionTests.payload($0))
            })
        }
        func model() -> AppModel {
            let proxy = SystemProxyManager(transactionURL: directory.appendingPathComponent("proxy.json"), runCommand: { _, _ in
                throw WeaveMacError.message("No system commands expected")
            })
            return AppModel(vault: vault, core: MihomoController(systemProxy: proxy), defaults: defaults)
        }
        func close() {
            defaults.removePersistentDomain(forName: defaultsName)
            try? FileManager.default.removeItem(at: directory)
        }
        struct Key: SubscriptionKeyStore {
            func loadKey(createIfMissing: Bool) throws -> SymmetricKey { SymmetricKey(size: .bits256) }
        }
    }
}
