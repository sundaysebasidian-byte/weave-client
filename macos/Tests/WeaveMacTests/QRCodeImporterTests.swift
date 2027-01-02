import AppKit
import CoreImage.CIFilterBuiltins
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers
@testable import WeaveMac

/// From a picture file on disk to what gets imported, called from the main actor as the app does.
@Suite("QR pictures") @MainActor
struct QRCodeImporterTests {
    private let node = "trojan://secret@example.invalid:443?sni=tls.invalid#One"
    private let other = "ss://aes-128-gcm:fixture@example.invalid:443#Two"
    private let address = "https://example.invalid/sub?token=0123456789abcdef"

    /// One pixel for each module, without the margin the generator adds.
    private func modules(_ text: String) throws -> CGImage {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        let output = try #require(filter.outputImage)
        let image = try #require(CIContext().createCGImage(output, from: output.extent))
        return try #require(image.cropping(to: CGRect(x: 1, y: 1, width: image.width - 2, height: image.height - 2)))
    }

    private func draw(_ size: CGSize, ground: CGColor?, _ body: (CGContext) throws -> Void) throws -> CGImage {
        let context = try #require(CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8, bytesPerRow: 0,
                                             space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        if let ground { context.setFillColor(ground); context.fill(CGRect(origin: .zero, size: size)) }
        context.interpolationQuality = .none
        try body(context)
        return try #require(context.makeImage())
    }

    /// Only the dark modules, in one colour.
    private func ink(_ text: String, _ color: CGColor, in frame: CGRect, _ context: CGContext) throws {
        let code = try modules(text)
        let bitmap = NSBitmapImageRep(cgImage: code)
        let step = frame.width / CGFloat(code.width)
        context.setFillColor(color)
        for y in 0..<code.height {
            for x in 0..<code.width where (bitmap.colorAt(x: x, y: y)?.usingColorSpace(.sRGB)?.redComponent ?? 1) < 0.5 {
                context.fill(CGRect(x: frame.minX + CGFloat(x) * step, y: frame.maxY - CGFloat(y + 1) * step, width: step, height: step))
            }
        }
    }

    private func read(_ image: CGImage, as type: UTType = .png, orientation: Int = 1) async throws -> [String] {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("weave-qr-\(UUID()).\(type.preferredFilenameExtension ?? "png")")
        defer { try? FileManager.default.removeItem(at: url) }
        let file = try #require(CGImageDestinationCreateWithURL(url as CFURL, type.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(file, image, [kCGImagePropertyOrientation: orientation] as CFDictionary)
        try #require(CGImageDestinationFinalize(file))
        return try await QRCodeImporter.read(url)
    }

    private let black = CGColor(gray: 0, alpha: 1), white = CGColor(gray: 1, alpha: 1)

    /// 0.5.1 stopped here, on every picture that had a code.
    @Test func aPictureReadFromTheMainActorComesBack() async throws {
        let image = try draw(CGSize(width: 600, height: 800), ground: white) {
            try ink(address, black, in: CGRect(x: 100, y: 200, width: 400, height: 400), $0)
        }
        #expect(try await read(image) == [address])
        #expect(try await read(image, as: .jpeg, orientation: 6) == [address])
    }

    @Test func codesWithoutPaperOrMarginAreRead() async throws {
        let whole = CGRect(x: 0, y: 0, width: 330, height: 330)
        // Cut to the edge, as a tight screenshot is.
        #expect(try await read(draw(whole.size, ground: white) { try ink(node, black, in: whole, $0) }) == [node])
        // Dark on a transparent ground, as many panels export it.
        #expect(try await read(draw(whole.size, ground: nil) { try ink(node, black, in: whole, $0) }) == [node])
        // Light on a dark or transparent ground.
        #expect(try await read(draw(whole.size, ground: black) { try ink(node, white, in: whole.insetBy(dx: 33, dy: 33), $0) }) == [node])
        #expect(try await read(draw(whole.size, ground: nil) { try ink(node, white, in: whole.insetBy(dx: 33, dy: 33), $0) }) == [node])
        // One pixel for each module.
        #expect(try await read(modules(node)) == [node])
    }

    @Test func aCodeInALargePictureIsRead() async throws {
        let size = CGSize(width: 4800, height: 3600)
        let corner = try draw(size, ground: CGColor(red: 0.9, green: 0.93, blue: 0.95, alpha: 1)) { context in
            context.setFillColor(white)
            context.fill(CGRect(x: 3000, y: 300, width: 700, height: 700))
            try ink(address, black, in: CGRect(x: 3060, y: 360, width: 580, height: 580), context)
        }
        #expect(try await read(corner, as: .jpeg) == [address])
        let filling = try draw(size, ground: white) { try ink(address, black, in: CGRect(x: 700, y: 100, width: 3400, height: 3400), $0) }
        #expect(try await read(filling, as: .jpeg) == [address])
    }

    @Test func severalCodesInOnePicture() async throws {
        func pair(_ first: String, _ second: String) throws -> CGImage {
            try draw(CGSize(width: 1200, height: 600), ground: white) {
                try ink(first, black, in: CGRect(x: 60, y: 60, width: 480, height: 480), $0)
                try ink(second, black, in: CGRect(x: 660, y: 60, width: 480, height: 480), $0)
            }
        }
        let nodes = try await read(pair(node, other))
        #expect(Set(nodes) == [node, other])
        let imported = try DirectSubscriptionImporter.inlinePayload(from: QRCodeImporter.subscription(in: nodes))
        #expect(Set(ClashNodeNames.parse(imported.payload)) == ["One", "Two"])
        let mixed = try await read(pair(node, address))
        #expect(mixed.count == 2)
        #expect(throws: (any Error).self) { try QRCodeImporter.subscription(in: mixed) }
        #expect(try QRCodeImporter.subscription(in: [address]) == address)
    }

    @Test func picturesWithoutACodeSaySo() async throws {
        let blank = try draw(CGSize(width: 300, height: 200), ground: white) { _ in }
        await #expect(throws: (any Error).self) { try await read(blank) }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("weave-qr-\(UUID()).png")
        defer { try? FileManager.default.removeItem(at: url) }
        try Data("not a picture".utf8).write(to: url)
        await #expect(throws: (any Error).self) { try await QRCodeImporter.read(url) }
        await #expect(throws: (any Error).self) { try await QRCodeImporter.read(url.appendingPathExtension("missing")) }
    }

    @Test func drawingsAreRead() async throws {
        let code = try modules(node), bitmap = NSBitmapImageRep(cgImage: code)
        var squares = ""
        for y in 0..<code.height {
            for x in 0..<code.width where (bitmap.colorAt(x: x, y: y)?.usingColorSpace(.sRGB)?.redComponent ?? 1) < 0.5 {
                squares += "<rect x=\"\(x)\" y=\"\(y)\" width=\"1\" height=\"1\"/>"
            }
        }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("weave-qr-\(UUID()).svg")
        defer { try? FileManager.default.removeItem(at: url) }
        try Data("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"\(code.width)\" height=\"\(code.height)\" viewBox=\"0 0 \(code.width) \(code.height)\">\(squares)</svg>".utf8).write(to: url)
        #expect(try await QRCodeImporter.read(url) == [node])
    }

    @Test func onlyATransferCodeIsTakenForATransfer() throws {
        let link = TransferLink(host: "192.168.1.20", port: 40000, token: String(repeating: "a", count: 32), key: Data(repeating: 7, count: 32))
        #expect(try QRCodeImporter.transferLink(in: [address, link.string]) == link.string)
        #expect(throws: (any Error).self) { try QRCodeImporter.transferLink(in: [address]) }
    }
}
