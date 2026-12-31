import CryptoKit
import Foundation
import Testing
import WeaveCoreRuntime

@Suite("Bounded file transfer")
struct ExactFileStreamTests {
    @Test(arguments: [0, 1, 65535, 65536, 65537, 2_000_127])
    func exactCopyAndIncrementalHash(_ count: Int) throws {
        let parent = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: parent, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: parent) }
        let source = parent.appendingPathComponent("input"), target = parent.appendingPathComponent("output")
        var expected = Data(repeating: 0x31, count: count)
        if count > 0 { expected[count - 1] = 0x67 }
        try expected.write(to: source)
        try Data().write(to: target)
        let input = try FileHandle(forReadingFrom: source), output = try FileHandle(forWritingTo: target)
        defer { try? input.close(); try? output.close() }
        try ExactFileStream.copy(input.fileDescriptor, to: output.fileDescriptor, count: Int64(count))
        #expect(try Data(contentsOf: target) == expected)
        try input.seek(toOffset: 0)
        var hash = SHA256()
        try ExactFileStream.read(input.fileDescriptor, count: Int64(count)) { hash.update(bufferPointer: $0) }
        #expect(hash.finalize() == SHA256.hash(data: expected))
        for delta in [-1, 1] {
            try input.seek(toOffset: 0)
            #expect(throws: ExactFileStream.Failure.self) {
                try ExactFileStream.read(input.fileDescriptor, count: Int64(count + delta)) { _ in }
            }
        }
        try input.seek(toOffset: 0)
        if count > 0 {
            #expect(throws: ExactFileStream.Failure.self) {
                try ExactFileStream.copy(input.fileDescriptor, to: -1, count: Int64(count))
            }
        }
    }
}
