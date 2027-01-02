import CryptoKit
import Foundation

/// The subscription already owns its potentially multi-megabyte String.
/// Preserve the exact UTF-8 digest without constructing a second full Data.
enum SubscriptionPayloadFingerprint {
    static let maximumScratchBytes = 64 * 1024

    struct Work: Equatable {
        let payloadBytes: Int
        let peakLogicalScratchBytes: Int
        let borrowedContiguousStorage: Bool
    }

    @discardableResult
    static func update(_ digest: inout SHA256, utf8Of value: String) -> Work {
        if let count = value.utf8.withContiguousStorageIfAvailable({ buffer -> Int in
            // The pointer is used synchronously, and never escapes this closure.
            if !buffer.isEmpty {
                digest.update(bufferPointer: UnsafeRawBufferPointer(buffer))
            }
            return buffer.count
        }) {
            return Work(payloadBytes: count, peakLogicalScratchBytes: 0, borrowedContiguousStorage: true)
        }
        return updateChunked(&digest, bytes: value.utf8)
    }

    /// Bridged/noncontiguous strings still use the identical bytes and ordering.
    /// Keep only one small local logical staging buffer, not an unbounded copy.
    @discardableResult
    static func updateChunked<Bytes: Sequence>(_ digest: inout SHA256, bytes: Bytes) -> Work
        where Bytes.Element == UInt8 {
        var staged: [UInt8] = []
        staged.reserveCapacity(maximumScratchBytes)
        var count = 0
        var peak = 0
        for byte in bytes {
            staged.append(byte)
            if staged.count == maximumScratchBytes {
                count += staged.count
                peak = max(peak, staged.count)
                digest.update(data: staged)
                staged.removeAll(keepingCapacity: true)
            }
        }
        if !staged.isEmpty {
            count += staged.count
            peak = max(peak, staged.count)
            digest.update(data: staged)
        }
        return Work(payloadBytes: count, peakLogicalScratchBytes: peak, borrowedContiguousStorage: false)
    }
}
