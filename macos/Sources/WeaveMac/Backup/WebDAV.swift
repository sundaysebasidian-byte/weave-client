import Foundation
import WeaveCoreRuntime

/// The few WebDAV requests a backup folder needs, over HTTPS with Basic auth and no redirects.
struct WebDAVClient: Sendable {
    let folder: URL
    private let authorization: String

    init(address: String, user: String, password: String) throws {
        var text = address.trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.hasSuffix("/") { text += "/" }
        guard let parts = URLComponents(string: text), parts.scheme?.lowercased() == "https", parts.host?.isEmpty == false,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil, let url = parts.url else {
            throw WeaveMacError.message("WebDAV 地址应是 https:// 开头的文件夹地址")
        }
        folder = url
        authorization = "Basic " + Data("\(user):\(password)".utf8).base64EncodedString()
    }

    static func isBackupName(_ name: String) -> Bool {
        name.wholeMatch(of: #/weave-[0-9]{13}-[0-9a-f]{12}\.weavebackup/#) != nil
    }

    static func newName(at date: Date = Date()) -> String {
        let suffix = UUID().uuidString.lowercased().replacingOccurrences(of: "-", with: "").prefix(12)
        return "weave-\(String(format: "%013lld", Int64(date.timeIntervalSince1970 * 1000)))-\(suffix).weavebackup"
    }

    /// Backup names in the folder, newest first.
    func list() async throws -> [String] {
        var request = self.request(folder, method: "PROPFIND")
        request.setValue("1", forHTTPHeaderField: "Depth")
        request.setValue("application/xml", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data("<?xml version=\"1.0\"?><propfind xmlns=\"DAV:\"><prop><resourcetype/></prop></propfind>".utf8)
        let (data, status) = try await send(request)
        guard status == 207, data.count <= 4 * 1024 * 1024 else { throw failure(status) }
        return Self.names(in: data)
    }

    static func names(in data: Data) -> [String] {
        let reader = HrefReader()
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.delegate = reader
        parser.parse()
        let names = reader.hrefs.compactMap { href -> String? in
            let name = href.split(separator: "/").last.map(String.init)?.removingPercentEncoding
            return name.flatMap { isBackupName($0) ? $0 : nil }
        }
        return Array(Set(names)).sorted(by: >)
    }

    func upload(_ data: Data, name: String) async throws {
        var request = self.request(folder.appendingPathComponent(name), method: "PUT")
        // Never overwrite an existing backup.
        request.setValue("*", forHTTPHeaderField: "If-None-Match")
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        request.httpBody = data
        let (_, status) = try await send(request)
        guard [200, 201, 204].contains(status) else { throw failure(status) }
    }

    func download(_ name: String) async throws -> Data {
        guard Self.isBackupName(name) else { throw WeaveMacError.message("这不是有效的 Weave 备份") }
        let (data, status) = try await send(request(folder.appendingPathComponent(name), method: "GET"))
        guard status == 200 else { throw failure(status) }
        guard data.count <= BackupCodec.maxBytes else { throw WeaveMacError.message("备份文件过大") }
        return data
    }

    private func request(_ url: URL, method: String) -> URLRequest {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 60)
        request.httpMethod = method
        request.setValue(authorization, forHTTPHeaderField: "Authorization")
        return request
    }

    private func send(_ request: URLRequest) async throws -> (Data, Int) {
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw failure(0) }
        return (data, http.statusCode)
    }

    private func failure(_ status: Int) -> WeaveMacError {
        status == 401 || status == 403 ? .message("WebDAV 账号或密码不正确")
            : .message(L("WebDAV 请求失败（HTTP %@）", status))
    }

    private final class NoRedirects: NSObject, URLSessionTaskDelegate, Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private final class HrefReader: NSObject, XMLParserDelegate {
        var hrefs: [String] = []
        private var current: String?

        func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?,
                    attributes: [String: String] = [:]) {
            current = name == "href" ? "" : nil
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { current?.append(string) }

        func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
            if name == "href", let current, hrefs.count < 10_000 { hrefs.append(current.trimmingCharacters(in: .whitespacesAndNewlines)) }
            current = nil
        }
    }
}
