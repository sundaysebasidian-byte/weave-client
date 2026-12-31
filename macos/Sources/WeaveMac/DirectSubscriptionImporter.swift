import WeaveCoreRuntime
import WeaveImport
import AppKit
import Foundation
import UniformTypeIdentifiers

/// Subscription content as received, before it is read.
struct FetchedSubscription: Sendable {
    var text: String
    var source: String
    var suggestedName: String
    var usage: SubscriptionUsage?
    var updateHours: Int?
}

struct ImportedSubscriptionPayload: Sendable {
    var suggestedName: String
    var source: String
    var payload: String
    /// Entries left out, with the reason in the app's source language.
    var skipped: [(name: String, reason: String)] = []
    var usage: SubscriptionUsage?
    var updateHours: Int?
}

enum DirectSubscriptionImporter {
    static let maxPayloadBytes = ClashProviderDocument.maxPayloadBytes

    static func fetch(_ rawValue: String, userAgent: String = "", hostResolver: SubscriptionHostResolver? = nil) async throws -> FetchedSubscription {
        let url = try validateRemoteURL(rawValue)
        let result = try await SubscriptionFetchOperation(userAgent: userAgent, hostResolver: hostResolver).fetch(url)
        try Task.checkCancellation()
        return FetchedSubscription(text: result.payload, source: url.absoluteString, suggestedName: result.url.host ?? "远程订阅",
                                   usage: result.usage.flatMap(SubscriptionUsage.init(header:)),
                                   updateHours: result.updateInterval.flatMap(SubscriptionUsage.updateHours(header:)))
    }

    @MainActor
    static func chooseFile() async throws -> FetchedSubscription? {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.plainText, .data]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.message = L("选择订阅或配置文件")
        guard panel.runModal() == .OK, let url = panel.url else { return nil }
        return try await Task.detached(priority: .userInitiated) {
            let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
            guard values.isRegularFile == true else {
                throw WeaveMacError.message("请选择普通配置文件")
            }
            guard let size = values.fileSize, size <= maxPayloadBytes else {
                throw WeaveMacError.message("订阅文件超过 5 MiB 限制")
            }
            let data = try Data(contentsOf: url, options: .mappedIfSafe)
            guard data.count <= maxPayloadBytes, let text = String(data: data, encoding: .utf8), Data(text.utf8) == data else {
                throw WeaveMacError.message("订阅文件不是严格 UTF-8 文本")
            }
            return FetchedSubscription(text: text, source: "file://local-import",
                                       suggestedName: url.deletingPathExtension().lastPathComponent)
        }.value
    }

    /// Text from a QR code or the address field.
    static func inline(_ text: String) -> FetchedSubscription {
        FetchedSubscription(text: text, source: "qr://inline", suggestedName: "二维码订阅")
    }

    static func inlinePayload(from text: String, account: ProfileAccount? = nil) throws -> ImportedSubscriptionPayload {
        try read(inline(text), account: account)
    }

    /// Reads any supported format into the core's own node list, dropping the entries it cannot use.
    static func read(_ fetched: FetchedSubscription, account: ProfileAccount? = nil) throws -> ImportedSubscriptionPayload {
        guard fetched.text.utf8.count <= maxPayloadBytes else {
            throw WeaveMacError.message("订阅内容超过 5 MiB 限制")
        }
        var text = NodeImport.clean(fetched.text)
        var skipped: [(name: String, reason: String)] = []
        var converted: String?
        for _ in 0..<3 where converted == nil {
            guard !NodeImport.isWebPage(text) else {
                throw WeaveMacError.message("订阅地址返回的是网页，不是订阅内容")
            }
            if let account, OpenVPNReader.matches(text) {
                text = try OpenVPNReader.withAccount(text, user: account.user, password: account.password)
            }
            if let result = try NodeImport.read(text) {
                skipped = result.skipped.map { ($0.name ?? "?", reason($0.reason)) }
                converted = result.payload
            } else if let inner = NodeImport.unwrap(text) {
                text = inner
            } else {
                converted = text
            }
        }
        let screened = try ProviderSecurity.screen(converted ?? text)
        skipped += screened.rejected.map { (ClashNodeNames.display($0), reason(.option)) }
        return ImportedSubscriptionPayload(suggestedName: fetched.suggestedName, source: fetched.source, payload: screened.payload,
                                           skipped: skipped, usage: fetched.usage, updateHours: fetched.updateHours)
    }

    static func reason(_ reason: SkipReason) -> String {
        switch reason {
        case .malformed: "无法解析"
        case .unknownProtocol: "不支持的协议"
        case .incomplete: "缺少必要字段"
        case .option: "含不支持的选项"
        }
    }

    static func validateRemoteURL(_ rawValue: String) throws -> URL {
        let trimmed = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard
            !trimmed.isEmpty,
            trimmed.utf8.count <= 8_192,
            let components = URLComponents(string: trimmed),
            components.scheme?.lowercased() == "https",
            components.user == nil,
            components.password == nil,
            components.fragment == nil,
            components.port.map({ (1...65_535).contains($0) }) ?? true,
            let host = components.host?.lowercased(),
            !host.isEmpty,
            host != "localhost",
            !host.hasSuffix(".localhost"),
            !host.hasSuffix(".local"),
            !PrivateIPv4.isAllowed(host),
            !host.contains(":"),
            let url = components.url
        else {
            throw WeaveMacError.message("订阅链接必须是无内嵌凭据的公网 HTTPS 地址")
        }
        return url
    }

}
