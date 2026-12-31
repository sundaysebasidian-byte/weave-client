import Foundation
#if canImport(Compression)
import Compression
#endif

/// The ZIP inside a `.weavebackup`: flat, small JSON entries only.
public enum BackupArchive {
    public static let maxEntries = 64
    public static let maxEntryBytes = 32 * 1024 * 1024
    public static let maxExpandedBytes = 64 * 1024 * 1024

    public static func validName(_ name: String) -> Bool {
        guard name.hasSuffix(".json") else { return false }
        let stem = name.dropLast(5).utf8
        return (1...40).contains(stem.count) && stem.allSatisfy {
            (97...122).contains($0) || (48...57).contains($0) || $0 == UInt8(ascii: "-")
        }
    }

    /// Stored entries, which every ZIP reader understands.
    public static func pack(_ entries: [String: Data]) throws -> Data {
        guard !entries.isEmpty, entries.count <= maxEntries, entries.keys.allSatisfy(validName),
              entries.values.allSatisfy({ $0.count <= maxEntryBytes }),
              entries.values.reduce(0, { $0 + $1.count }) <= maxExpandedBytes else { throw ImportFailure("备份内容过大") }
        var out = Data(), directory = Data()
        for name in entries.keys.sorted() {
            let body = entries[name]!, encoded = Data(name.utf8), checksum = crc32(body), offset = UInt32(out.count)
            var shared = Data()
            shared.little(UInt16(20)) // version needed
            shared.little(UInt16(0x0800)) // UTF-8 names
            shared.little(UInt16(0)) // stored
            shared.little(UInt32(0x0021_0000)) // 1980-01-01 00:00
            shared.little(checksum)
            shared.little(UInt32(body.count))
            shared.little(UInt32(body.count))
            shared.little(UInt16(encoded.count))
            shared.little(UInt16(0)) // extra
            out.little(UInt32(0x0403_4b50))
            out.append(shared)
            out.append(encoded)
            out.append(body)
            directory.little(UInt32(0x0201_4b50))
            directory.little(UInt16(20))
            directory.append(shared)
            directory.little(UInt16(0)) // comment
            directory.little(UInt16(0)) // disk
            directory.little(UInt16(0)) // internal attributes
            directory.little(UInt32(0)) // external attributes
            directory.little(offset)
            directory.append(encoded)
        }
        let start = UInt32(out.count)
        out.append(directory)
        out.little(UInt32(0x0605_4b50))
        out.little(UInt32(0))
        out.little(UInt16(entries.count))
        out.little(UInt16(entries.count))
        out.little(UInt32(directory.count))
        out.little(start)
        out.little(UInt16(0))
        return out
    }

    /// Reads through the central directory, so entries written with data descriptors work too.
    public static func unpack(_ archive: Data) throws -> [String: Data] {
        let invalid = ImportFailure("备份内容格式无效")
        let data = [UInt8](archive)
        func number(_ at: Int, _ width: Int) throws -> Int {
            guard at >= 0, at + width <= data.count else { throw invalid }
            return (0..<width).reduce(0) { $0 | Int(data[at + $1]) << ($1 * 8) }
        }
        guard data.count >= 22 else { throw invalid }
        var end = data.count - 22
        while end >= 0, try number(end, 4) != 0x0605_4b50 {
            guard data.count - end < 22 + 65_535 else { throw invalid }
            end -= 1
        }
        guard end >= 0 else { throw invalid }
        let count = try number(end + 10, 2)
        var at = try number(end + 16, 4)
        guard count > 0, count <= maxEntries else { throw invalid }
        var entries: [String: Data] = [:]
        var total = 0
        for _ in 0..<count {
            guard try number(at, 4) == 0x0201_4b50 else { throw invalid }
            let method = try number(at + 10, 2), checksum = try number(at + 16, 4)
            let packed = try number(at + 20, 4), size = try number(at + 24, 4)
            let nameLength = try number(at + 28, 2), local = try number(at + 42, 4)
            let next = at + 46 + nameLength + (try number(at + 30, 2)) + (try number(at + 32, 2))
            guard at + 46 + nameLength <= data.count else { throw invalid }
            let name = String(decoding: data[(at + 46)..<(at + 46 + nameLength)], as: UTF8.self)
            total += size
            guard validName(name), entries[name] == nil, size <= maxEntryBytes, total <= maxExpandedBytes,
                  try number(local, 4) == 0x0403_4b50 else { throw invalid }
            let start = local + 30 + (try number(local + 26, 2)) + (try number(local + 28, 2))
            guard start <= data.count, packed <= data.count - start else { throw invalid }
            let raw = Data(data[start..<(start + packed)])
            let body: Data
            switch method {
            case 0: body = raw
            case 8: body = try inflate(raw, size: size)
            default: throw invalid
            }
            guard body.count == size, Int(crc32(body)) == checksum else { throw invalid }
            entries[name] = body
            at = next
        }
        return entries
    }

    private static func inflate(_ data: Data, size: Int) throws -> Data {
        #if canImport(Compression)
        if size == 0 { return Data() }
        // One spare byte shows an entry that expands past its declared size.
        var out = [UInt8](repeating: 0, count: size + 1)
        let written = data.withUnsafeBytes { input in
            compression_decode_buffer(&out, out.count, input.bindMemory(to: UInt8.self).baseAddress!, data.count,
                                      nil, COMPRESSION_ZLIB)
        }
        guard written == size else { throw ImportFailure("备份内容格式无效") }
        return Data(out[0..<size])
        #else
        throw ImportFailure("备份内容格式无效")
        #endif
    }

    private static let table: [UInt32] = (0..<256).map { seed in
        (0..<8).reduce(UInt32(seed)) { value, _ in value & 1 == 1 ? 0xEDB8_8320 ^ (value >> 1) : value >> 1 }
    }

    static func crc32(_ data: Data) -> UInt32 {
        ~data.reduce(~UInt32(0)) { table[Int(($0 ^ UInt32($1)) & 0xFF)] ^ ($0 >> 8) }
    }
}

private extension Data {
    mutating func little<T: FixedWidthInteger>(_ value: T) {
        Swift.withUnsafeBytes(of: value.littleEndian) { append(contentsOf: $0) }
    }
}
