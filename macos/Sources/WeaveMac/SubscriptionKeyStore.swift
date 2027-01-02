import WeaveCoreRuntime
import CryptoKit
import Foundation
import LocalAuthentication
import Security

protocol SubscriptionKeyStore {
    func loadKey(createIfMissing: Bool) throws -> SymmetricKey
}

/// A fresh noninteracting authentication context is scoped to one read. It does
/// not grant access or alter the stored ACL. Unsupported/denied reads are failures,
/// never retried here with interactive authentication.
enum ColdKeychainRead {
    // The existing SecItem queries use the file-based macOS login keychain.
    // Read its default status before any cold secret query. A known locked
    // or unobservable keychain must enter the ordinary visible UI instead;
    // a legacy framework must never be asked for an item before its default
    // chain is confirmed unlocked and readable. This is not access approval:
    // the actual noninteracting SecItem query still enforces its original ACL.
    static func readyForColdRead(result: OSStatus, flags: SecKeychainStatus) -> Bool {
        result == errSecSuccess && flags & kSecUnlockStateStatus != 0 &&
            flags & kSecReadPermStatus != 0
    }

    static func defaultFileKeychainReady() -> Bool {
        var keychain: SecKeychain?
        guard SecKeychainCopyDefault(&keychain) == errSecSuccess, let keychain else { return false }
        var flags: SecKeychainStatus = 0
        let result = SecKeychainGetStatus(keychain, &flags)
        return readyForColdRead(result: result, flags: flags)
    }

    static func copy(_ identity: [String: Any],
                     defaultReady: () -> Bool = { ColdKeychainRead.defaultFileKeychainReady() },
                     perform: ([String: Any]) -> (OSStatus, Data?) = { query in
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        return (status, item as? Data)
    }) -> (OSStatus, Data?) {
        guard defaultReady() else { return (errSecInteractionNotAllowed, nil) }
        var query = identity
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        let context = LAContext()
        context.interactionNotAllowed = true
        query[kSecUseAuthenticationContext as String] = context
        // Also explicitly disallow authentication UI for the older file-based
        // login-keychain shim. Neither option grants permission. An unsupported
        // combination fails ordinary admission; no second read or global toggle.
        query[kSecUseAuthenticationUI as String] = kSecUseAuthenticationUIFail
        return perform(query)
    }
}

struct KeychainSubscriptionKeyStore: SubscriptionKeyStore {
    static func coldReadOnly() -> Self {
        Self(read: { ColdKeychainRead.copy(identity) }, insert: { _ in errSecInteractionNotAllowed })
    }

    var read: () -> (OSStatus, Data?) = {
        var query = identity
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        return (status, item as? Data)
    }
    var insert: (Data) -> OSStatus = { data in
        var query = identity
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        return SecItemAdd(query as CFDictionary, nil)
    }

    func loadKey(createIfMissing: Bool) throws -> SymmetricKey {
        let (status, data) = read()
        if status == errSecSuccess { return try validatedKey(data) }
        guard status == errSecItemNotFound else { throw failure(status) }
        guard createIfMissing else {
            throw WeaveMacError.message("订阅库的 Keychain 密钥缺失；已禁止写入，请恢复原钥匙串或加密备份")
        }
        let key = SymmetricKey(size: .bits256)
        let bytes = key.withUnsafeBytes { Data($0) }
        let inserted = insert(bytes)
        // A second app instance may have created the same item. Always use the persisted key.
        guard inserted == errSecSuccess || inserted == errSecDuplicateItem else { throw failure(inserted) }
        let (readStatus, saved) = read()
        guard readStatus == errSecSuccess else { throw failure(readStatus) }
        if inserted == errSecSuccess, saved != bytes {
            throw WeaveMacError.message("Keychain 密钥回读不一致；已禁止写入订阅库")
        }
        return try validatedKey(saved)
    }

    private func validatedKey(_ data: Data?) throws -> SymmetricKey {
        guard let data, data.count == 32 else {
            throw WeaveMacError.message("Keychain 密钥格式无效；已禁止写入订阅库")
        }
        return SymmetricKey(data: data)
    }

    private func failure(_ status: OSStatus) -> WeaveMacError {
        .message(L("Keychain 不可用（%@）；请解锁钥匙串并重新打开 Weave，原订阅库保持不变", status))
    }

    private static var identity: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "io.weave.client.macos",
            kSecAttrAccount as String: "subscription-master-key-v1",
        ]
    }
}
