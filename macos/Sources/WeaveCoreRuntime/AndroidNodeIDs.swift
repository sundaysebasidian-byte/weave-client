import CryptoKit
import Foundation

extension ClashProviderDocument {
    /// The identifiers Android derives for these nodes, so a backup can name them on both platforms.
    package func androidNodeIDs() -> [String: String] {
        var counts: [String: Int] = [:]
        var result: [String: String] = [:]
        for (index, proxy) in (proxies.sequence.map(Array.init) ?? []).enumerated() {
            let fingerprint = "\((proxy["type"]?.string ?? "").lowercased())\u{0}\(names[index])"
            let occurrence = counts[fingerprint, default: 0]
            counts[fingerprint] = occurrence + 1
            let digest = SHA256.hash(data: Data("\(fingerprint)\u{0}\(occurrence)".utf8))
            result[names[index]] = digest.prefix(8).map { String(format: "%02x", $0) }.joined()
        }
        return result
    }
}
