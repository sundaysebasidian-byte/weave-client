import Darwin
import Foundation

/// Reads `netstat -rn` and confirms that the routes of one interface together cover the public
/// address space. The core splits it into several prefixes, so no single route is expected.
package enum TunRouteCoverage {
    /// `excluding` are the networks the user keeps off the tunnel, as `address/prefix`.
    package static func isComplete(ipv4: String, ipv6: String, device: String, excluding: [String] = []) -> Bool {
        let v4 = destinations(in: ipv4, device: device)
        let v6 = destinations(in: ipv6, device: device)
        // 1.0.0.0 to 223.255.255.255, and the top 16 bits of 100:: to fdff::.
        return (v4.contains("default") || covers((v4 + excluding).compactMap(range4), from: 1 << 24, through: (224 << 24) - 1)) &&
            (v6.contains("default") || covers(v6.compactMap(range6) + excluding.compactMap(excluded6), from: 0x0100, through: 0xfdff))
    }

    private static func covers(_ ranges: [ClosedRange<UInt64>], from: UInt64, through: UInt64) -> Bool {
        var next = from
        for range in ranges.sorted(by: { $0.lowerBound < $1.lowerBound }) {
            if range.lowerBound > next { break }
            if range.upperBound >= next { next = range.upperBound + 1 }
            if next > through { return true }
        }
        return false
    }

    /// netstat drops trailing zero octets, and the prefix too when it is a whole number of octets.
    private static func range4(_ destination: String) -> ClosedRange<UInt64>? {
        let parts = destination.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count <= 2 else { return nil }
        let octets = parts[0].split(separator: ".", omittingEmptySubsequences: false).map { UInt64($0) }
        guard (1...4).contains(octets.count), octets.allSatisfy({ $0 != nil && $0! <= 255 }) else { return nil }
        let prefix = parts.count == 2 ? Int(parts[1]) : octets.count * 8
        guard let prefix, (0...32).contains(prefix) else { return nil }
        var address: UInt64 = 0
        for index in 0..<4 { address = address << 8 | (index < octets.count ? octets[index]! : 0) }
        let size: UInt64 = 1 << UInt64(32 - prefix)
        let start = address / size * size
        return start...(start + size - 1)
    }

    /// Only the first 16 bits decide coverage here; longer prefixes are too small to matter.
    private static func range6(_ destination: String) -> ClosedRange<UInt64>? {
        let parts = destination.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count == 2, let prefix = Int(parts[1]), (0...16).contains(prefix) else { return nil }
        var address = in6_addr()
        guard inet_pton(AF_INET6, String(parts[0]), &address) == 1 else { return nil }
        let head = withUnsafeBytes(of: &address) { UInt64($0[0]) << 8 | UInt64($0[1]) }
        let size: UInt64 = 1 << UInt64(16 - prefix)
        let start = head / size * size
        return start...(start + size - 1)
    }

    /// An exclusion takes its whole 16-bit block out of the check, as the pieces left of it are
    /// longer prefixes than `range6` reads.
    private static func excluded6(_ network: String) -> ClosedRange<UInt64>? {
        let parts = network.split(separator: "/")
        guard parts.count == 2, let prefix = Int(parts[1]) else { return nil }
        return range6("\(parts[0])/\(min(prefix, 16))")
    }

    private static func destinations(in table: String, device: String) -> Set<String> {
        var interfaceIndex: Int?
        var flagsIndex: Int?
        var result = Set<String>()
        for line in table.split(whereSeparator: \.isNewline) {
            let columns = line.split(whereSeparator: \.isWhitespace).map(String.init)
            if columns.first == "Destination" {
                interfaceIndex = columns.firstIndex(of: "Netif")
                flagsIndex = columns.firstIndex(of: "Flags")
                continue
            }
            guard let interfaceIndex, let flagsIndex,
                  columns.count > max(interfaceIndex, flagsIndex),
                  columns[interfaceIndex] == device,
                  columns[flagsIndex].contains("U"),
                  !columns[flagsIndex].contains("R"), !columns[flagsIndex].contains("B"),
                  let destination = columns.first else { continue }
            result.insert(destination)
        }
        return result
    }
}
