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
    /// Node collections that could not be read.
    var missing: [String] = []
    var usage: SubscriptionUsage?
    var updateHours: Int?
}

enum DirectSubscriptionImporter {
    static let maxPayloadBytes = ClashProviderDocument.maxPayloadBytes

    static func fetch(_ rawValue: String, userAgent: String = "", headers: [String: [String]] = [:],
                      hostResolver: SubscriptionHostResolver? = nil) async throws -> FetchedSubscription {
        let url = try validateRemoteURL(SubscriptionLink.adapted(rawValue))
        let result = try await SubscriptionFetchOperation(userAgent: userAgent, headers: headers, hostResolver: hostResolver,
                                                          proxy: SystemProxyRoute.proxy).fetch(url)
        try Task.checkCancellation()
        return FetchedSubscription(text: result.payload, source: rawValue, suggestedName: result.url.host ?? "远程订阅",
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
        guard await panel.choose() == .OK, let url = panel.url else { return nil }
        return try await Task.detached(priority: .userInitiated) {
            let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
            guard values.isRegularFile == true else {
                throw WeaveMacError.message("请选择普通配置文件")
            }
            guard let size = values.fileSize, size <= maxPayloadBytes else {
                throw WeaveMacError.message("订阅文件超过 5 MiB 限制")
            }
            let data = try Data(contentsOf: url, options: .mappedIfSafe)
            let text = String(decoding: data, as: UTF8.self)
            guard data.count <= maxPayloadBytes, Data(text.utf8) == data else {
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
        try finish(content(fetched, account: account), fetched: fetched, downloads: [:], core: nil)
    }

    /// As above, also downloading the node collections a Clash configuration refers to and asking
    /// the bundled core which nodes it refuses. `complete` fails when a collection is missing, so
    /// an update never replaces a subscription with half of it.
    static func read(_ fetched: FetchedSubscription, account: ProfileAccount?, core: URL?, complete: Bool, userAgent: String = "",
                     hostResolver: SubscriptionHostResolver? = nil) async throws -> ImportedSubscriptionPayload {
        let content = try await Task.detached(priority: .userInitiated) { try Self.content(fetched, account: account) }.value
        var downloads: [SubscriptionContent.Collection: SubscriptionContent.Download] = [:]
        var remaining = maxPayloadBytes
        for collection in content.collections where downloads[collection] == nil {
            do {
                guard let url = URL(string: SubscriptionLink.escaped(collection.address), relativeTo: URL(string: fetched.source))?.absoluteString,
                      url != fetched.source else { throw WeaveMacError.message("节点集合地址格式无效") }
                let child = try await fetch(url, userAgent: userAgent, headers: collection.headers, hostResolver: hostResolver)
                remaining -= child.text.utf8.count
                guard remaining >= 0 else { throw WeaveMacError.message("节点集合总大小超过限制") }
                downloads[collection] = .text(child.text)
            } catch {
                try Task.checkCancellation()
                if complete { throw error }
                downloads[collection] = .failed
            }
        }
        let received = downloads
        return try await Task.detached(priority: .userInitiated) {
            let result = try finish(content, fetched: fetched, downloads: received, core: core)
            if complete, !result.missing.isEmpty { throw WeaveMacError.message("节点集合未返回可用节点，原订阅已保留") }
            return result
        }.value
    }

    private static func content(_ fetched: FetchedSubscription, account: ProfileAccount?) throws -> SubscriptionContent {
        guard fetched.text.utf8.count <= maxPayloadBytes else {
            throw WeaveMacError.message("订阅内容超过 5 MiB 限制")
        }
        return try SubscriptionContent(fetched.text, account: account.map { ($0.user, $0.password) })
    }

    private static func finish(_ content: SubscriptionContent, fetched: FetchedSubscription,
                               downloads: [SubscriptionContent.Collection: SubscriptionContent.Download], core: URL?) throws -> ImportedSubscriptionPayload {
        let nodes = try content.nodes(downloads)
        var payload = nodes.payload
        var skipped = nodes.skipped.map { (name: $0.name.map(ClashNodeNames.display) ?? "?", reason: reason($0.reason)) }
        skipped += nodes.missing.map { (name: $0, reason: "下载失败") }
        if let core {
            let checked = try CoreNodeCheck.screen(payload, executable: core)
            payload = checked.payload
            skipped += checked.refused.map { (name: ClashNodeNames.display($0), reason: reason(.option)) }
        }
        return ImportedSubscriptionPayload(suggestedName: fetched.suggestedName, source: fetched.source, payload: payload,
                                           skipped: skipped, missing: nodes.missing, usage: fetched.usage, updateHours: fetched.updateHours)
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
