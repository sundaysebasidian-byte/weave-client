import CryptoKit
import Foundation

/// No migration from the existing start-in-menu toggle. It never overrides onboarding,
/// locking or a disabled menu.
enum LightweightLaunchPolicy {
    static let preferenceKey = "weave.macos.lightweight-startup"
    static let qualifiedBinaryKey = "weave.macos.lightweight-qualified-binary"

    static func useColdStartup(defaults: UserDefaults,
                               binaryIdentity: () -> String? = { currentBinaryIdentity() }) -> Bool {
        guard defaults.bool(forKey: preferenceKey)
            && (defaults.object(forKey: "weave.macos.menu-bar") as? Bool ?? true)
            && defaults.bool(forKey: "weave.macos.permission-guide")
            && !defaults.bool(forKey: "weave.macos.app-lock") else { return false }
        guard let recorded = defaults.string(forKey: qualifiedBinaryKey), validIdentity(recorded),
              let current = binaryIdentity(), validIdentity(current) else { return false }
        return recorded == current
    }

    static func validIdentity(_ value: String) -> Bool {
        value.utf8.count == 64 && value.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    /// A changed executable, including a newly signed/rebuilt binary with the
    /// same displayed version, requires the normal visible first startup. Read
    /// once, and only by someone who turned this on.
    private static let entryBinaryIdentity = fingerprintBinary(at: Bundle.main.executableURL)
    static func currentBinaryIdentity() -> String? { entryBinaryIdentity }

    /// One buffer for the whole file. Foundation's reads are autoreleased, and before the app runs
    /// nothing drains them: that kept a copy of the entire executable until Weave quit.
    static func fingerprintBinary(at url: URL?) -> String? {
        guard let url else { return nil }
        let file = open(url.path, O_RDONLY | O_CLOEXEC)
        guard file >= 0 else { return nil }
        defer { close(file) }
        return withUnsafeTemporaryAllocation(byteCount: 64 * 1024, alignment: 16) { buffer -> String? in
            var digest = SHA256(), hasBytes = false
            while true {
                let count = read(file, buffer.baseAddress, buffer.count)
                if count < 0, errno == EINTR { continue }
                guard count >= 0 else { return nil }
                guard count > 0 else { break }
                digest.update(bufferPointer: UnsafeRawBufferPointer(rebasing: buffer[..<count]))
                hasBytes = true
            }
            return hasBytes ? digest.finalize().map { String(format: "%02x", $0) }.joined() : nil
        }
    }

    static func needsFullInterface(loaded: Bool, readOnly: Bool, hasSubscriptions: Bool) -> Bool {
        !loaded || readOnly || !hasSubscriptions
    }
}

/// The exact successfully read values, handed once to the one AppModel.
/// This operation is strictly noninteracting and never creates storage. Failure
/// selects the original ordinary entry before any interactive read; the saved
/// preference is unchanged. The candidate vault is discarded on an override error.
@MainActor
struct LightweightPreparedStartup {
    let vault: SubscriptionVault
    let overrideText: String

    static func prepare(directory: URL? = nil,
                        keyStore: any SubscriptionKeyStore = KeychainSubscriptionKeyStore.coldReadOnly(),
                        readOverride: () -> String? = {
                            SecretStore(service: "io.weave.client.macos.override").readForColdStartup("config")
                        }) -> Self? {
        let vault = SubscriptionVault(directory: directory, keyStore: keyStore, loadNow: false)
        guard vault.loadExistingForColdStartup(), let overrideText = readOverride(),
              overrideText.isEmpty || (try? JSONDecoder().decode(OverrideSettings.self,
                                                                  from: Data(overrideText.utf8))) != nil else { return nil }
        return Self(vault: vault, overrideText: overrideText)
    }
}
