import Foundation
import Network
import Testing
import WeaveCoreRuntime
@testable import WeaveMac

@Suite("LAN transfer receiver", .timeLimit(.minutes(1)))
struct LANTransferClientTests {
    @Test func cancellingAfterTheRequestStopsTheFetch() async throws {
        let peer = try await LANTransferPeer.start(responseDelay: .seconds(1))
        defer { peer.listener.cancel() }
        let transfer = Task { try await LANTransferClient.fetch(peer.link) }
        var requests = peer.requests.makeAsyncIterator()
        let request: Void? = await requests.next()
        try #require(request != nil)

        transfer.cancel()
        await #expect(throws: CancellationError.self) { try await transfer.value }
    }

    @Test func cancelledTaskCanExitBeforeStartingTheConnection() async throws {
        let peer = try await LANTransferPeer.start()
        defer { peer.listener.cancel() }
        let transfer = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await LANTransferClient.fetch(peer.link)
        }

        await #expect(throws: CancellationError.self) { try await transfer.value }
    }

    @Test func timedOutReceiverCanRetryAgainstAResponsivePeer() async throws {
        let slowPeer = try await LANTransferPeer.start(responseDelay: .seconds(2))
        defer { slowPeer.listener.cancel() }
        let stalled = Task { try await LANTransferClient.fetch(slowPeer.link, timeout: .milliseconds(500)) }
        var requests = slowPeer.requests.makeAsyncIterator()
        let request: Void? = await requests.next()
        try #require(request != nil)

        do {
            _ = try await stalled.value
            Issue.record("The stalled transfer completed without a timeout")
        } catch {
            #expect(error.localizedDescription.contains("局域网导入超时"))
        }

        let readyPeer = try await LANTransferPeer.start()
        defer { readyPeer.listener.cancel() }
        let received = try await LANTransferClient.fetch(readyPeer.link, timeout: .seconds(3))
        #expect(received == LANTransferPeer.payload)
    }

    @Test func aRepeatedHeaderDoesNotStopTheApp() async throws {
        let peer = try await LANTransferPeer.start(extraHeaders: "X-Path: one\r\nx-path: two\r\n")
        defer { peer.listener.cancel() }
        #expect(try await LANTransferClient.fetch(peer.link, timeout: .seconds(5)) == LANTransferPeer.payload)
    }
}

/// A native TCP peer bound only to loopback, with a finite delay even on test failure.
private struct LANTransferPeer {
    let listener: NWListener
    let link: TransferLink
    let requests: AsyncStream<Void>
    static let payload = Data("fixture packet".utf8)

    static func start(responseDelay: DispatchTimeInterval = .seconds(0), extraHeaders: String = "") async throws -> Self {
        let host = "127.0.0.1"
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: NWEndpoint.Host(host), port: .any)
        let listener = try NWListener(using: parameters, on: .any)
        let queue = DispatchQueue(label: "io.weave.tests.lan-peer")
        let (requests, requestEvents) = AsyncStream.makeStream(of: Void.self)
        let response = Data("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.weave.transfer\r\nContent-Length: \(payload.count)\r\n\(extraHeaders)\r\n".utf8) + payload

        listener.newConnectionHandler = { connection in
            connection.start(queue: queue)
            connection.receive(minimumIncompleteLength: 1, maximumLength: 8_192) { data, _, _, error in
                guard error == nil, let data, !data.isEmpty else { connection.cancel(); return }
                requestEvents.yield(())
                queue.asyncAfter(deadline: .now() + responseDelay) {
                    connection.send(content: response, completion: .contentProcessed { _ in connection.cancel() })
                }
            }
        }
        let port: UInt16 = try await withCheckedThrowingContinuation { continuation in
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    listener.stateUpdateHandler = nil
                    guard let port = listener.port else {
                        listener.cancel()
                        continuation.resume(throwing: WeaveMacError.message("Loopback listener opened without a port"))
                        return
                    }
                    continuation.resume(returning: port.rawValue)
                case .failed(let error):
                    listener.stateUpdateHandler = nil
                    listener.cancel()
                    continuation.resume(throwing: error)
                default:
                    break
                }
            }
            listener.start(queue: queue)
        }
        return Self(listener: listener, link: TransferLink(host: host, port: port,
            token: String(repeating: "a", count: 32), key: Data(repeating: 0, count: 32)), requests: requests)
    }
}
