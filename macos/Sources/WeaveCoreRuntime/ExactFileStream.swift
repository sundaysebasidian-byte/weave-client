import Darwin

/// Read an already opened descriptor in constant space. The caller owns both
/// descriptors. A callback must consume the bytes before returning.
package enum ExactFileStream {
    package enum Failure: Error { case changed, io }

    package static func read(_ source: Int32, count: Int64, consume: (UnsafeRawBufferPointer) throws -> Void) throws {
        guard count >= 0 else { throw Failure.changed }
        let buffer = UnsafeMutableRawBufferPointer.allocate(byteCount: 64 * 1024, alignment: 16)
        defer { buffer.deallocate() }
        var remaining = count
        while true {
            let size = Darwin.read(source, buffer.baseAddress!, buffer.count)
            if size < 0 && errno == EINTR { continue }
            guard size >= 0 else { throw Failure.io }
            if size == 0 {
                guard remaining == 0 else { throw Failure.changed }
                return
            }
            guard Int64(size) <= remaining else { throw Failure.changed }
            try consume(UnsafeRawBufferPointer(start: buffer.baseAddress, count: size))
            remaining -= Int64(size)
        }
    }

    package static func copy(_ source: Int32, to destination: Int32, count: Int64) throws {
        try read(source, count: count) { bytes in
            var offset = 0
            while offset < bytes.count {
                let written = Darwin.write(destination, bytes.baseAddress!.advanced(by: offset), bytes.count - offset)
                if written < 0 && errno == EINTR { continue }
                guard written > 0 else { throw Failure.io }
                offset += written
            }
        }
    }
}
