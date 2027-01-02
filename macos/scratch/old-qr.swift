// The 0.5.1 importer, with the file named instead of chosen.
import AppKit
import CoreImage.CIFilterBuiltins
@preconcurrency import Vision
struct Failure: Error { let text: String }
enum Old {
    @MainActor static func read(_ url: URL) async throws -> String? {
        guard let image = NSImage(contentsOf: url), let cgImage = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { throw Failure(text: "image") }
        return try await withCheckedThrowingContinuation { continuation in
            let request = VNDetectBarcodesRequest { request, error in
                if let error { continuation.resume(throwing: error); return }
                let value = (request.results as? [VNBarcodeObservation])?.first(where: { $0.symbology == .qr })?.payloadStringValue
                if let value { continuation.resume(returning: value) } else { continuation.resume(throwing: Failure(text: "none")) }
            }
            request.symbologies = [.qr]
            DispatchQueue.global(qos: .userInitiated).async {
                do { try VNImageRequestHandler(cgImage: cgImage).perform([request]) } catch { continuation.resume(throwing: error) }
            }
        }
    }
}
@main struct Main {
    @MainActor static func main() async throws {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data("https://example.invalid/sub?token=1".utf8)
        let rep = NSCIImageRep(ciImage: filter.outputImage!.transformed(by: .init(scaleX: 8, y: 8)))
        let bitmap = NSBitmapImageRep(ciImage: rep.ciImage)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("qr.png")
        try bitmap.representation(using: .png, properties: [:])!.write(to: url)
        do { print("READ", try await Old.read(url) ?? "nil") } catch { print("ERROR", error) }
    }
}
