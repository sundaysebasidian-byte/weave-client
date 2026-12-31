import Foundation
import Testing
@testable import WeaveImport

@Suite("Backup archive")
struct BackupArchiveTests {
    @Test func entriesComeBackByteForByte() throws {
        let entries = ["manifest.json": Data("{\"a\":1}".utf8), "local-rules.json": Data("[]".utf8),
                       "subscriptions.json": Data(String(repeating: "東京", count: 4000).utf8)]
        let packed = try BackupArchive.pack(entries)
        #expect(try BackupArchive.unpack(packed) == entries)
        #expect(BackupArchive.crc32(Data("123456789".utf8)) == 0xCBF4_3926)
    }

    @Test func damagedAndForeignArchivesAreRefused() throws {
        let packed = try BackupArchive.pack(["manifest.json": Data("{}".utf8)])
        for size in 0..<packed.count {
            #expect(throws: ImportFailure.self) { try BackupArchive.unpack(Data(packed.prefix(size))) }
        }
        var flipped = packed
        flipped[30 + "manifest.json".utf8.count] ^= 1
        #expect(throws: ImportFailure.self) { try BackupArchive.unpack(flipped) }
        #expect(throws: ImportFailure.self) { try BackupArchive.pack(["../evil.json": Data()]) }
    }

    #if canImport(Compression)
    /// Android streams its ZIP: deflated entries with sizes after the data.
    @Test func compressedStreamedEntriesAreRead() throws {
        let fixture = "UEsDBBQACAAIAAAAIQAAAAAAAAAAAAAAAAANAAAAbWFuaWZlc3QuanNvbqtWSssvyk0sUbJSKk9NLEvVTUpMzi4tUNJRyssvSUUTVcDJUaoFAFBLBwgWWY8ZJwAAAEkAAABQSwECFAMUAAgACAAAACEAFlmPGScAAABJAAAADQAAAAAAAAAAAAAAgAEAAAAAbWFuaWZlc3QuanNvblBLBQYAAAAAAQABADsAAABiAAAAAAA="
        let entries = try BackupArchive.unpack(try #require(Data(base64Encoded: fixture)))
        #expect(entries["manifest.json"] == Data(#"{"format":"weave-backup","note":"weave-backup weave-backup weave-backup"}"#.utf8))
    }
    #endif
}
