import AVFoundation
import CoreVideo
import CryptoKit
import Foundation
import Darwin

@main
enum AnalyzeFrames {
    static func main() async throws {
        guard ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true",
              ProcessInfo.processInfo.environment["RUNNER_ENVIRONMENT"] == "github-hosted",
              CommandLine.arguments.count == 2 else { exit(64) }
        let asset = AVURLAsset(url: URL(fileURLWithPath: CommandLine.arguments[1]))
        guard let track = try await asset.loadTracks(withMediaType: .video).first else { exit(65) }
        let reader = try AVAssetReader(asset: asset)
        let settings: [String: Any] = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: settings)
        output.alwaysCopiesSampleData = false
        guard reader.canAdd(output) else { exit(65) }
        reader.add(output); guard reader.startReading() else { exit(65) }
        var frames: [[String: Any]] = []
        while let s = output.copyNextSampleBuffer() {
            guard let image = CMSampleBufferGetImageBuffer(s) else { exit(65) }
            let t=CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(s))
            guard t.isFinite else { exit(65) }
            CVPixelBufferLockBaseAddress(image,.readOnly)
            let width=CVPixelBufferGetWidth(image),height=CVPixelBufferGetHeight(image),stride=CVPixelBufferGetBytesPerRow(image)
            guard width>0,height>0,let base=CVPixelBufferGetBaseAddress(image) else { CVPixelBufferUnlockBaseAddress(image,.readOnly);exit(65) }
            // Sample the actual encoded UI frames at a sparse fixed raster;
            // the hash responds to visible changes without retaining extra images.
            var pixels=Data()
            for y in Swift.stride(from: 0,to:height,by:max(1,height/32)) {
                for x in Swift.stride(from: 0,to:width,by:max(1,width/48)) {
                    let ptr=base.advanced(by:y*stride+x*4).assumingMemoryBound(to:UInt8.self)
                    pixels.append(contentsOf: UnsafeBufferPointer(start:ptr,count:4))
                }
            }
            CVPixelBufferUnlockBaseAddress(image,.readOnly)
            let hash=SHA256.hash(data:pixels).map{String(format:"%02x",$0)}.joined()
            frames.append(["t":t,"pixelHash":hash])
        }
        guard reader.status == .completed,frames.count>5 else {exit(66)}
        frames.sort{($0["t"] as! Double)<($1["t"] as! Double)}
        let times=frames.map{$0["t"] as! Double};let intervals=zip(times.dropFirst(),times).map{pair in (pair.0-pair.1)*1000}
        guard intervals.allSatisfy({$0>0}) else{exit(66)}
        let ordered=intervals.sorted()
        func p(_ q:Double)->Double{ordered[max(0,Int(ceil(Double(ordered.count)*q))-1)]}
        let result:[String:Any]=["scope":"actual owned-window recorded video sample cadence, not GPU present timing",
          "frames":frames,"frameCount":frames.count,"distinctRasterHashes":Set(frames.map{$0["pixelHash"] as! String}).count,
          "intervalP50ms":p(0.5),"intervalP95ms":p(0.95),"maxIntervalMs":ordered.last!,"intervalsOver50ms":intervals.filter{$0>50}.count]
        print(String(decoding:try JSONSerialization.data(withJSONObject:result,options:.sortedKeys),as:UTF8.self))
    }
}
