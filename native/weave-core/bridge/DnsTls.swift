import Foundation
import Network
import Security

// Only the standalone test process installs a private anchor, before the first request.
private var fixtureRoot: SecCertificate?

private final class Signal<Value>: @unchecked Sendable {
    private let ready = DispatchSemaphore(value: 0)
    private(set) var value: Value?
    func finish(_ result: Value) {
        value = result
        ready.signal()
    }
    func wait(until deadline: DispatchTime) -> Value? {
        ready.wait(timeout: deadline) == .success ? value : nil
    }
}

private enum OpenResult { case ready, unreachable, failed }

private func openTLS(_ ip: UnsafePointer<CChar>?, _ port: UInt16, _ name: UnsafePointer<CChar>?,
                     _ bytes: UnsafePointer<UInt8>?, _ length: UInt32, _ timeout: UInt32) -> UnsafeMutableRawPointer? {
    let deadline = DispatchTime.now() + .milliseconds(Int(timeout))
    let host = String(cString: name!)
    let tls = NWProtocolTLS.Options()
    let options = tls.securityProtocolOptions
    let queue = DispatchQueue.global(qos: .userInitiated)
    if case .name = NWEndpoint.Host(host) {
        sec_protocol_options_set_tls_server_name(options, host)
    }
    sec_protocol_options_set_min_tls_protocol_version(options, .TLSv12)
    let root = fixtureRoot
    sec_protocol_options_set_verify_block(options, { _, trustObject, complete in
        let trust = sec_trust_copy_ref(trustObject).takeRetainedValue()
        guard SecTrustSetPolicies(trust, SecPolicyCreateSSL(true, host as CFString)) == errSecSuccess,
              SecTrustSetNetworkFetchAllowed(trust, false) == errSecSuccess else {
            complete(false)
            return
        }
        if let cert = root {
            guard SecTrustSetAnchorCertificates(trust, [cert] as CFArray) == errSecSuccess,
                  SecTrustSetAnchorCertificatesOnly(trust, true) == errSecSuccess else {
                complete(false)
                return
            }
        }
        var error: CFError?
        let valid = SecTrustEvaluateWithError(trust, &error)
        if !valid && root != nil {
            fputs("TLS fixture trust failure for \(host) \(String(describing: error))\n", stderr)
        }
        complete(valid)
    }, queue)
    let tcp = NWProtocolTCP.Options()
    tcp.noDelay = true
    // Keep an unanswered TCP SYN from consuming the entire two-second lookup.
    tcp.connectionTimeout = 1
    let connection = NWConnection(host: NWEndpoint.Host(String(cString: ip!)),
                                  port: NWEndpoint.Port(rawValue: port)!,
                                  using: NWParameters(tls: tls, tcp: tcp))
    let opening = Signal<OpenResult>()
    let gate = NSLock()
    connection.stateUpdateHandler = { state in
        let result: OpenResult
        switch state {
        case .ready: result = .ready
        case .waiting(let error), .failed(let error):
            if root != nil { fputs("TLS fixture network failure for \(host) \(error)\n", stderr) }
            switch error {
            case .posix(.ECONNREFUSED), .posix(.ENETUNREACH), .posix(.EHOSTUNREACH), .posix(.ETIMEDOUT):
                result = .unreachable
            case .tls: result = .failed
            default:
                if case .waiting = state { return }
                result = .failed
            }
        default: return
        }
        // Waiting and failure can both be reported for a single connection.
        gate.lock()
        defer { gate.unlock() }
        if opening.value == nil { opening.finish(result) }
    }
    connection.start(queue: queue)
    let connected = opening.wait(until: deadline)
    connection.stateUpdateHandler = nil
    guard connected == .ready else {
        connection.cancel()
        return connected == .unreachable ? weave_lab_tls_unreachable_v1() : nil
    }
    let sent = Signal<Bool>()
    connection.send(content: Data(bytes: bytes!, count: Int(length)), completion: .contentProcessed { error in
        sent.finish(error == nil)
    })
    guard sent.wait(until: deadline) == true else {
        if root != nil { fputs("TLS fixture send failed for \(host)\n", stderr) }
        connection.cancel()
        return nil
    }
    return Unmanaged.passRetained(connection).toOpaque()
}

private func readTLS(_ handle: UnsafeMutableRawPointer?, _ bytes: UnsafeMutablePointer<UInt8>?,
                     _ length: UInt32, _ timeout: UInt32) -> Int32 {
    let connection = Unmanaged<NWConnection>.fromOpaque(handle!).takeUnretainedValue()
    let result = Signal<Data>()
    connection.receive(minimumIncompleteLength: 1, maximumLength: Int(length)) { data, _, _, _ in
        result.finish(data ?? Data())
    }
    // Never capture the borrowed Rust buffer in a callback that might outlive the deadline.
    guard let data = result.wait(until: .now() + .milliseconds(Int(timeout))) else { return -1 }
    if data.isEmpty { return 0 }
    data.copyBytes(to: bytes!, count: data.count)
    return Int32(data.count)
}

private func writeTLS(_ handle: UnsafeMutableRawPointer?, _ bytes: UnsafePointer<UInt8>?,
                      _ length: UInt32, _ timeout: UInt32) -> Int32 {
    let connection = Unmanaged<NWConnection>.fromOpaque(handle!).takeUnretainedValue()
    let sent = Signal<Bool>()
    connection.send(content: Data(bytes: bytes!, count: Int(length)), completion: .contentProcessed { error in
        sent.finish(error == nil)
    })
    return sent.wait(until: .now() + .milliseconds(Int(timeout))) == true ? 0 : -1
}

private func closeTLS(_ handle: UnsafeMutableRawPointer?) {
    Unmanaged<NWConnection>.fromOpaque(handle!).takeRetainedValue().cancel()
}

func dnsTLSCallbacks() -> weave_tls_callbacks {
    weave_tls_callbacks(open_tls: openTLS, read_tls: readTLS, close_tls: closeTLS, write_tls: writeTLS)
}

func probeTLS(_ port: UInt16, ca: String) throws {
    let certificate = try Data(contentsOf: URL(fileURLWithPath: ca))
    fixtureRoot = SecCertificateCreateWithData(nil, certificate as CFData)!
    var table = dnsTLSCallbacks()
    precondition(weave_lab_probe_tls_v2(port, &table) == 0)
}
