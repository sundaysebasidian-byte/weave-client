import WeaveCoreRuntime
import WeaveImport
import CryptoKit
import Combine
import Foundation

@MainActor
final class SubscriptionVault: ObservableObject {
    @Published private(set) var subscriptions: [MacSubscription] = []
    @Published var lastError: String?
    @Published private(set) var isReadOnly = true
    @Published private(set) var isLoaded = false

    private let fileURL: URL
    private let keyStore: any SubscriptionKeyStore
    private var key: SymmetricKey?
    private let productionBackgroundLoad: Bool
    private struct Loaded: Sendable {
        let subscriptions: [MacSubscription]
        let key: SymmetricKey
    }
    private var backgroundLoad: Task<Result<Loaded, Error>, Never>?


    /// `loadNow` is false in the app: after an update macOS asks for the keychain password before
    /// the key can be read, and a window has to be up to say so.
    init(directory: URL? = nil, keyStore: any SubscriptionKeyStore = KeychainSubscriptionKeyStore(),
         loadNow: Bool = true, productionBackgroundLoad: Bool = false) {
        self.keyStore = keyStore
        self.productionBackgroundLoad = productionBackgroundLoad
        let support = directory ?? FileManager.default.urls(
            for: .applicationSupportDirectory,
            in: .userDomainMask
        ).first!.appendingPathComponent("Weave", isDirectory: true)
        fileURL = support.appendingPathComponent("subscriptions.enc")
        if loadNow { load() }
    }

    // The file, authenticated decryption and Keychain operation are exactly
    // the same for direct construction and the real presentation launch.
    private nonisolated static func read(_ fileURL: URL, keyStore: any SubscriptionKeyStore) throws -> Loaded {
        try FileManager.default.createDirectory(
            at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true,
            attributes: [.posixPermissions: 0o700]
        )
        let encrypted: Data?
        do { encrypted = try Data(contentsOf: fileURL) }
        catch CocoaError.fileReadNoSuchFile { encrypted = nil }
        let loadedKey = try keyStore.loadKey(createIfMissing: encrypted == nil)
        let values: [MacSubscription]
        if let encrypted {
            let box = try AES.GCM.SealedBox(combined: encrypted)
            let plaintext = try AES.GCM.open(box, using: loadedKey)
            values = try JSONDecoder().decode([MacSubscription].self, from: plaintext)
        } else { values = [] }
        return Loaded(subscriptions: values, key: loadedKey)
    }

    private func publish(_ result: Result<Loaded, Error>) {
        guard !isLoaded else { return }
        defer { isLoaded = true }
        switch result {
        case .success(let value):
            subscriptions = value.subscriptions
            key = value.key
            isReadOnly = false
        case .failure(let error):
            lastError = L("无法打开本机订阅库，已禁止写入；原文件保持不变。%@", describe(error))
        }
    }

    func load() {
        guard !isLoaded, backgroundLoad == nil else { return }
        publish(Result { try Self.read(fileURL, keyStore: keyStore) })
    }

    /// Only default production construction opts in. Do not cross the actor
    /// with injected test key-store instances or change their contract.
    func loadForPresentation() async {
        guard !isLoaded else { return }
        guard productionBackgroundLoad else { load(); return }
        let task: Task<Result<Loaded, Error>, Never>
        if let backgroundLoad { task = backgroundLoad }
        else {
            let url = fileURL
            task = Task.detached(priority: .userInitiated) {
                Result { try Self.read(url, keyStore: KeychainSubscriptionKeyStore()) }
            }
            backgroundLoad = task
        }
        let result = await task.value
        backgroundLoad = nil
        publish(result)
    }

    func importTransfer(_ items: [TransferSubscription]) async throws {
        try requireWritable()
        let now = Date()
        let imported = try await Task.detached(priority: .userInitiated) {
            try items.map { item in
                let document = try ClashProviderDocument(item.payload)
                return MacSubscription(
                    id: UUID(),
                    name: item.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        ? "未命名订阅" : String(item.name.prefix(80)),
                    source: item.source,
                    payload: try document.sanitized(),
                    nodeCount: document.names.count,
                    updatedAt: now
                )
            }
        }.value
        try Task.checkCancellation()
        try commit(subscriptions + imported)
    }

    func add(_ imported: ImportedSubscriptionPayload, name: String, options: SubscriptionOptions) async throws {
        try requireWritable()
        let value = try await Task.detached(priority: .userInitiated) {
            let document = try ClashProviderDocument(imported.payload)
            return MacSubscription(id: UUID(), name: String(name.prefix(80)), source: imported.source,
                                   payload: try document.sanitized(), nodeCount: document.names.count, updatedAt: Date(),
                                   options: options == SubscriptionOptions() ? nil : options, usage: imported.usage,
                                   checkedAt: Date(), serverHours: imported.updateHours)
        }.value
        try Task.checkCancellation()
        try commit(subscriptions + [value])
    }

    func update(
        original: MacSubscription,
        name: String,
        source: String,
        payload: String,
    ) async throws {
        try requireWritable()
        guard subscriptions.first(where: { $0.id == original.id }) == original else {
            throw WeaveMacError.message("订阅已被修改或移除，请返回订阅列表后重试")
        }
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedName.isEmpty else {
            throw WeaveMacError.message("订阅名称不能为空")
        }
        let prepared = try await Task.detached(priority: .userInitiated) {
            let document = try ClashProviderDocument(payload)
            return (try document.sanitized(), document.names.count)
        }.value
        try Task.checkCancellation()
        guard let index = subscriptions.firstIndex(where: { $0.id == original.id }), subscriptions[index] == original else {
            throw WeaveMacError.message("校验期间订阅已被修改或移除，请返回订阅列表后重试")
        }
        var updated = subscriptions
        updated[index].name = String(trimmedName.prefix(80))
        updated[index].source = String(source.trimmingCharacters(in: .whitespacesAndNewlines).prefix(8_192))
        if !prepared.0.utf8.elementsEqual(original.payload.utf8) {
            updated[index].previous = original.payload
            updated[index].payload = prepared.0
            updated[index].nodeCount = prepared.1
        }
        updated[index].updatedAt = Date()
        updated[index].updateNote = nil
        try commit(updated)
    }

    /// No suspension between the final routing review and the encrypted write.
    func applyAutomatic(_ refresh: AutomaticRefresh, usage: SubscriptionUsage?, hours: Int?) throws {
        try requireWritable()
        guard let index = subscriptions.firstIndex(where: { $0.id == refresh.original.id }),
              subscriptions[index] == refresh.original,
              subscriptions[index].payload.utf8.elementsEqual(refresh.original.payload.utf8),
              subscriptions[index].source.utf8.elementsEqual(refresh.original.source.utf8) else {
            throw WeaveMacError.message("校验期间订阅已被修改或移除，请返回订阅列表后重试")
        }
        var values = subscriptions
        let now = Date()
        if !refresh.payload.utf8.elementsEqual(refresh.original.payload.utf8) {
            values[index].previous = refresh.original.payload
            values[index].payload = refresh.payload
            values[index].nodeCount = refresh.count
            values[index].updatedAt = now
        }
        values[index].checkedAt = now
        values[index].usage = usage
        values[index].serverHours = hours
        values[index].updateNote = nil
        try commit(values)
    }

    /// Changes a subscription's local fields; the content goes through `update`.
    func modify(_ id: UUID, _ change: (inout MacSubscription) -> Void) throws {
        try requireWritable()
        guard let index = subscriptions.firstIndex(where: { $0.id == id }) else { return }
        var updated = subscriptions
        change(&updated[index])
        if updated != subscriptions { try commit(updated) }
    }

    /// Swaps the content back to the one before the last update.
    func rollback(_ id: UUID) throws {
        try modify(id) { value in
            guard let previous = value.previous else { return }
            value.previous = value.payload
            value.payload = previous
            value.nodeCount = ClashNodeNames.parse(previous).count
            value.updatedAt = Date()
        }
    }

    /// Takes restored subscriptions, keeping their identifiers so routes still point at them.
    func restore(_ values: [MacSubscription], replacing: Bool) throws {
        try requireWritable()
        let incoming = Set(values.map(\.id))
        try commit(replacing ? values : subscriptions.filter { !incoming.contains($0.id) } + values)
    }

    func remove(_ subscription: MacSubscription) {
        do {
            try commit(subscriptions.filter { $0.id != subscription.id })
        } catch {
            lastError = error.localizedDescription
        }
    }

    func exportItems() -> [TransferSubscription] {
        subscriptions.map {
            TransferSubscription(name: $0.name, source: $0.source, payload: $0.payload)
        }
    }

    private func requireWritable() throws {
        guard !isReadOnly, key != nil else {
            throw WeaveMacError.message(lastError ?? "订阅库处于只读恢复状态")
        }
    }

    private func commit(_ values: [MacSubscription]) throws {
        try requireWritable()
        guard let key else { throw WeaveMacError.message("订阅库密钥不可用") }
        let data = try JSONEncoder().encode(values)
        let sealed = try AES.GCM.seal(data, using: key)
        guard let combined = sealed.combined else {
            throw WeaveMacError.message("无法加密订阅库")
        }
        try combined.write(to: fileURL, options: [.atomic, .completeFileProtection])
        subscriptions = values
        lastError = nil
    }
}
