import CommonCrypto
import CryptoKit
import Foundation
import Security
import WeaveCoreRuntime
import WeaveImport

/// Android's passphrase-encrypted container:
/// `WVBK`, version, PBKDF2 iterations, salt, IV, then AES-256-GCM over a ZIP with the header authenticated.
enum BackupCodec {
    static let fileExtension = "weavebackup"
    static let minimumPassphrase = 8
    static let maxBytes = 64 * 1024 * 1024
    private static let magic = Data("WVBK".utf8)
    private static let iterations = 310_000
    private static let headerBytes = 4 + 1 + 4 + 16 + 12

    static func encrypt(_ entries: [String: Data], passphrase: String, iterations: Int = iterations) throws -> Data {
        guard passphrase.count >= minimumPassphrase else { throw WeaveMacError.message("备份密码至少 8 个字符") }
        let archive = try BackupArchive.pack(entries)
        let salt = try random(16), iv = try random(12)
        var header = magic
        header.append(2)
        withUnsafeBytes(of: UInt32(iterations).bigEndian) { header.append(contentsOf: $0) }
        header.append(salt)
        header.append(iv)
        let box = try AES.GCM.seal(archive, using: try key(passphrase, salt: salt, iterations: iterations),
                                   nonce: AES.GCM.Nonce(data: iv), authenticating: header)
        let result = header + box.ciphertext + box.tag
        guard result.count <= maxBytes else { throw WeaveMacError.message("备份文件过大") }
        return result
    }

    static func decrypt(_ data: Data, passphrase: String) throws -> [String: Data] {
        let invalid = WeaveMacError.message("这不是有效的 Weave 备份")
        guard data.count <= maxBytes else { throw WeaveMacError.message("备份文件过大") }
        let bytes = Data(data) // Rebase a slice to index zero.
        guard bytes.count > headerBytes + 16, bytes.prefix(4) == magic else { throw invalid }
        guard (1...2).contains(bytes[4]) else { throw WeaveMacError.message("不支持的备份版本") }
        let count = bytes[5..<9].reduce(0) { $0 << 8 | Int($1) }
        guard (100_000...5_000_000).contains(count) else { throw invalid }
        let header = Data(bytes.prefix(headerBytes))
        let salt = Data(bytes[9..<25]), iv = Data(bytes[25..<37])
        let key = try key(passphrase, salt: salt, iterations: count)
        let archive: Data
        do {
            let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: iv),
                                            ciphertext: bytes[headerBytes..<(bytes.count - 16)], tag: bytes.suffix(16))
            archive = try AES.GCM.open(box, using: key, authenticating: header)
        } catch {
            throw WeaveMacError.message("密码错误或备份已损坏")
        }
        return try BackupArchive.unpack(archive)
    }

    private static func random(_ count: Int) throws -> Data {
        var data = Data(count: count)
        let status = data.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, count, $0.baseAddress!) }
        guard status == errSecSuccess else { throw WeaveMacError.message("无法生成随机数") }
        return data
    }

    private static func key(_ passphrase: String, salt: Data, iterations: Int) throws -> SymmetricKey {
        var derived = [UInt8](repeating: 0, count: 32)
        let password = Array(passphrase.utf8)
        let status = salt.withUnsafeBytes { saltBytes in
            password.withUnsafeBytes { passwordBytes in
                CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2),
                                     passwordBytes.bindMemory(to: CChar.self).baseAddress, password.count,
                                     saltBytes.bindMemory(to: UInt8.self).baseAddress, salt.count,
                                     CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(iterations), &derived, derived.count)
            }
        }
        guard status == kCCSuccess else { throw WeaveMacError.message("密码错误或备份已损坏") }
        return SymmetricKey(data: derived)
    }
}
