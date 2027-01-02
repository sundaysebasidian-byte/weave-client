import CryptoKit
import Foundation
import WeaveCoreRuntime

/// Where backups go on a server, and whether they are made automatically.
struct WebDAVSettings: Codable, Equatable {
    var address = ""
    var user = ""
    var automatic = false
}

extension AppModel {
    private static var webDAVKey: String { "weave.macos.webdav" }
    private static var digestKey: String { "weave.macos.webdav.digest" }
    private static var backupTimeKey: String { "weave.macos.webdav.time" }

    var webDAVSettings: WebDAVSettings {
        UserDefaults.standard.data(forKey: Self.webDAVKey)
            .flatMap { try? JSONDecoder().decode(WebDAVSettings.self, from: $0) } ?? WebDAVSettings()
    }

    var lastWebDAVBackup: Date? { UserDefaults.standard.object(forKey: Self.backupTimeKey) as? Date }

    /// The password and the backup passphrase stay in the keychain.
    func saveWebDAV(_ settings: WebDAVSettings, password: String, passphrase: String) throws {
        _ = try WebDAVClient(address: settings.address, user: settings.user, password: password)
        if settings.automatic && passphrase.count < BackupCodec.minimumPassphrase {
            throw WeaveMacError.message("备份密码至少 8 个字符")
        }
        let secrets = SecretStore()
        try secrets.write(password, for: "webdav-password")
        try secrets.write(passphrase, for: "webdav-passphrase")
        UserDefaults.standard.set(try JSONEncoder().encode(settings), forKey: Self.webDAVKey)
        UserDefaults.standard.removeObject(forKey: Self.digestKey)
        objectWillChange.send()
    }

    func removeWebDAV() throws {
        let secrets = SecretStore()
        try secrets.write("", for: "webdav-password")
        try secrets.write("", for: "webdav-passphrase")
        for key in [Self.webDAVKey, Self.digestKey, Self.backupTimeKey] { UserDefaults.standard.removeObject(forKey: key) }
        objectWillChange.send()
    }

    func backupContent() -> BackupContent {
        var content = BackupContent()
        content.fromMac = true
        content.subscriptions = vault.subscriptions
        content.routing = routing
        for set in routing.ruleSets { content.ruleEntries[set.id] = ruleEntries(set.id) }
        content.palette = preferences.palette
        content.updateHours = preferences.updateHours
        content.selectedSubscription = selectedSubscriptionID
        content.selectedNode = selectedNodeName
        content.configOverride = configOverride
        content.policyPacks = policyPacks
        return content
    }

    func exportBackup(passphrase: String) async throws -> Data {
        guard !vault.isReadOnly else { throw WeaveMacError.message("订阅库处于只读恢复状态") }
        let content = backupContent()
        let version = AppUpdater.currentVersion
        return try await Task.detached(priority: .userInitiated) {
            try BackupCodec.encrypt(try BackupDocument.entries(content, appVersion: version), passphrase: passphrase)
        }.value
    }

    func openBackup(_ data: Data, passphrase: String) async throws -> BackupContent {
        try await Task.detached(priority: .userInitiated) {
            try BackupDocument.read(try BackupCodec.decrypt(data, passphrase: passphrase))
        }.value
    }

    /// Replaces subscriptions and routing with the backup's. An Android backup keeps the Mac-only
    /// choices it cannot hold: app rules and hosts.
    func restoreBackup(_ content: BackupContent) throws {
        var restored = content.routing
        if !content.fromMac {
            restored.apps = routing.apps
            restored.hosts = routing.hosts
            restored.dnsRules = routing.dnsRules
        }
        for (id, entries) in content.ruleEntries { try restoreRuleEntries(entries, for: id) }
        if let packs = content.policyPacks { try savePolicies(PolicyStore.merged(policyPacks, restoring: packs).packs) }
        if let override = content.configOverride { try saveOverride(override) }
        if !content.subscriptions.isEmpty { try vault.restore(content.subscriptions, replacing: true) }
        if let palette = content.palette { preferences.palette = palette }
        if let hours = content.updateHours, AppPreferences.updateChoices.contains(hours) { preferences.updateHours = hours }
        if let id = content.selectedSubscription, vault.subscriptions.contains(where: { $0.id == id }) {
            selectSubscription(id)
            selectNode(content.selectedNode)
        } else if !vault.subscriptions.contains(where: { $0.id == selectedSubscriptionID }) {
            selectSubscription(vault.subscriptions.first?.id)
        }
        // After the selection, which would otherwise clear a group used as the default exit.
        updateRouting { $0 = restored }
    }

    func webDAVClient() throws -> WebDAVClient {
        let settings = webDAVSettings
        return try WebDAVClient(address: settings.address, user: settings.user, password: SecretStore().read("webdav-password"))
    }

    /// Uploads a backup unless nothing changed since the last one.
    @discardableResult
    func uploadWebDAVBackup(force: Bool) async throws -> Bool {
        let client = try webDAVClient()
        let passphrase = SecretStore().read("webdav-passphrase")
        let content = backupContent()
        let version = AppUpdater.currentVersion
        let digest = try await Task.detached(priority: .utility) { try Self.digest(content, version: version) }.value
        if !force, digest == UserDefaults.standard.string(forKey: Self.digestKey) { return false }
        let data = try await exportBackup(passphrase: passphrase)
        try await client.upload(data, name: WebDAVClient.newName())
        UserDefaults.standard.set(digest, forKey: Self.digestKey)
        UserDefaults.standard.set(Date(), forKey: Self.backupTimeKey)
        objectWillChange.send()
        return true
    }

    /// Every six hours at most, and only when something the backup holds has changed.
    func backUpIfDue() async {
        guard webDAVSettings.automatic, !vault.isReadOnly,
              Date().timeIntervalSince(max(lastWebDAVBackup ?? .distantPast, backupCompared ?? .distantPast)) >= 6 * 3600 else { return }
        // Telling whether anything changed reads every subscription again, so it is not asked every ten minutes.
        if (try? await uploadWebDAVBackup(force: false)) != nil { backupCompared = Date() }
    }

    /// Leaves out the manifest and check times, which change without anything worth keeping changing.
    private nonisolated static func digest(_ content: BackupContent, version: String) throws -> String {
        var stable = content
        stable.createdAt = Date(timeIntervalSince1970: 0)
        for index in stable.subscriptions.indices {
            stable.subscriptions[index].checkedAt = nil
            stable.subscriptions[index].updatedAt = Date(timeIntervalSince1970: 0)
            stable.subscriptions[index].usage = nil
            stable.subscriptions[index].updateNote = nil
        }
        let entries = try BackupDocument.entries(stable, appVersion: version)
        var hash = SHA256()
        for name in entries.keys.sorted() where name != "manifest.json" { hash.update(data: entries[name]!) }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        hash.update(data: try encoder.encode(stable.routing))
        // Sets encode in a different order on every launch.
        let settings = stable.subscriptions.map { subscription -> SubscriptionOptions in
            var options = subscription.settings
            options.hidden = []
            return options
        }
        hash.update(data: try encoder.encode(settings))
        hash.update(data: try encoder.encode(stable.subscriptions.map { $0.settings.hidden.sorted() }))
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
