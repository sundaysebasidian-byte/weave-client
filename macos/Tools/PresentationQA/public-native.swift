import CryptoKit
import Foundation

@main
struct PublicNative {
    static func main() async {
        let environment = ProcessInfo.processInfo.environment
        guard environment["GITHUB_ACTIONS"] == "true",
              environment["RUNNER_ENVIRONMENT"] == "github-hosted",
              environment["GITHUB_REPOSITORY_ID"] == "1335945585",
              environment["GITHUB_REF"] == "refs/heads/qa/macos-044-resource-tun-r3-0101" else { exit(64) }
        do {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.timeoutIntervalForRequest = 12
            configuration.timeoutIntervalForResource = 15
            configuration.urlCache = nil
            configuration.httpCookieStorage = nil
            // Intentionally use default CFNetwork system transport. Do not
            // provide an explicit proxy dictionary, resolver override or trust delegate.
            let session = URLSession(configuration: configuration)
            defer { session.invalidateAndCancel() }
            let (bytes, response) = try await session.data(from: URL(string: "https://example.com/")!)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200,
                  http.url?.scheme == "https", http.url?.host == "example.com", bytes.count >= 128 else { exit(65) }
            let hash = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            let result: [String: Any] = ["status": http.statusCode, "bytes": bytes.count, "sha256": hash,
                                         "defaultTLSValidation": true, "defaultSystemTransport": true]
            print(String(decoding: try JSONSerialization.data(withJSONObject: result, options: .sortedKeys), as: UTF8.self))
        } catch {
            let error = error as NSError
            print("{\"errorDomain\":\"\(error.domain)\",\"errorCode\":\(error.code)}")
            exit(66)
        }
    }
}
