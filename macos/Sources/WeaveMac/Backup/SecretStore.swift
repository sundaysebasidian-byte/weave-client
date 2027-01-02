import Foundation
import Security
import WeaveCoreRuntime

/// Small secrets the app needs again without asking, kept in the login keychain.
struct SecretStore: Sendable {
    var service = "io.weave.client.macos.backup"

    func read(_ account: String) -> String {
        var query = base(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    /// Cold startup distinguishes a genuinely absent item (the normal empty
    /// value) from an authentication/access/transport failure. No fallback secret
    /// or protected routing defaults on a failed read.
    func readForColdStartup(_ account: String,
                            reader: ([String: Any]) -> (OSStatus, Data?) = { ColdKeychainRead.copy($0) }) -> String? {
        let (status, data) = reader(base(account))
        if status == errSecItemNotFound && data == nil { return "" }
        guard status == errSecSuccess, let data, !data.isEmpty,
              let value = String(data: data, encoding: .utf8) else { return nil }
        return value
    }

    /// An empty value removes the item.
    func write(_ value: String, for account: String) throws {
        let query = base(account)
        SecItemDelete(query as CFDictionary)
        guard !value.isEmpty else { return }
        var item = query
        item[kSecValueData as String] = Data(value.utf8)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(item as CFDictionary, nil)
        guard status == errSecSuccess else { throw WeaveMacError.message(L("无法写入钥匙串（%@）", Int(status))) }
    }

    private func base(_ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }
}
