import AppKit
import CryptoKit
import Foundation
import Security
import WeaveCoreRuntime
import WeaveImport

/// Keeps the app current from the repository's macOS releases. A download replaces the app only
/// when it is a newer version signed with the same certificate as the running one.
@MainActor
final class AppUpdater: ObservableObject {
    enum State: Equatable {
        case idle, checking, upToDate
        case downloading(String)
        /// Verified and waiting for a restart.
        case ready(String)
        /// A newer version this copy cannot install by itself.
        case available(String)
        case failed(String)
    }

    @Published private(set) var state = State.idle
    @Published var automatic: Bool {
        didSet {
            defaults.set(automatic, forKey: Self.automaticKey)
            if automatic { Task { await check() } }
        }
    }
    @Published private(set) var lastChecked: Date?

    static let automaticKey = "weave.macos.auto-update-app"
    /// SHA-1 of the certificate that signs published releases (.github/workflows/macos-release.yml).
    nonisolated static let releaseLeaf = "b084291fcb0cb32612587dae7c7f4e21b7aef099"
    private static let checkedKey = "weave.macos.update-checked"
    private static let stagedKey = "weave.macos.update-staged"
    private static var root: URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("io.weave.client.macos/update", isDirectory: true)
    }
    private let defaults: UserDefaults
    private var release: UpdateFeed.Release?
    private var prepared: URL?
    @Published private(set) var installationIssue: String?

    func dismissInstallationIssue() {
        installationIssue = nil
    }

    private func installationFailed(_ reason: String) {
        installationIssue = reason
        state = .failed(reason)
    }

    /// Expose the previous signed bundle for a deliberate, manual recovery, never a silent downgrade.
    static var previousFolder: URL {
        root.deletingLastPathComponent().appendingPathComponent("previous", isDirectory: true)
    }
    func revealPrevious() {
        NSWorkspace.shared.open(Self.previousFolder)
    }
    private var timer: Task<Void, Never>?

    init(defaults: UserDefaults) {
        self.defaults = defaults
        automatic = defaults.object(forKey: Self.automaticKey) as? Bool ?? true
        lastChecked = defaults.object(forKey: Self.checkedKey) as? Date
    }

    static var currentVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.0.0"
    }

    /// Checks shortly after launch and then once a day while the app runs.
    func start() {
        guard timer == nil, Bundle.main.bundleURL.pathExtension == "app" else { return }
        timer = Task { [weak self] in
            await self?.recoverDownload()
            try? await Task.sleep(for: .seconds(20))
            while !Task.isCancelled {
                if let self, self.automatic, Self.checkDue(last: self.lastChecked, now: Date()) {
                    await self.check()
                }
                try? await Task.sleep(for: .seconds(3600))
            }
        }
    }

    static func checkDue(last: Date?, now: Date) -> Bool {
        guard let last else { return true }
        let age = now.timeIntervalSince(last)
        return age < 0 || age >= 23 * 3600
    }

    private func checked() {
        lastChecked = Date()
        defaults.set(lastChecked, forKey: Self.checkedKey)
    }

    /// A staged copy survives a quit or a system permission prompt. The
    /// preference names a version only. Never load an arbitrary path from it.
    private func recoverDownload() async {
        guard state == .idle, let version = defaults.string(forKey: Self.stagedKey) else { return }
        guard let value = AppVersion(version), value.pre.isEmpty, value.description == version,
              let current = AppVersion(Self.currentVersion), value > current,
              Self.signingLeaf() == Self.releaseLeaf else {
            defaults.removeObject(forKey: Self.stagedKey)
            return
        }
        state = .checking
        let app = Self.root.appendingPathComponent("unpacked/Weave.app", isDirectory: true)
        let valid = await Task.detached(priority: .utility) {
            (try? AppUpdater.verify(app, version: version)) != nil
        }.value
        if valid {
            prepared = app
            state = .ready(version)
        } else {
            defaults.removeObject(forKey: Self.stagedKey)
            defaults.removeObject(forKey: Self.checkedKey)
            lastChecked = nil
            state = .idle
        }
    }

    func check() async {
        switch state {
        case .checking, .downloading, .ready: return
        default: break
        }
        if installationIssue != nil { installationIssue = nil }
        if case .failed = state, prepared != nil {
            state = .idle
            await recoverDownload()
            if case .ready = state { return }
        }
        state = .checking
        do {
            var request = URLRequest(url: URL(string: "https://api.github.com/repos/\(UpdateFeed.repository)/releases?per_page=50")!,
                                     cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
            request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
            request.setValue("Weave-Update", forHTTPHeaderField: "User-Agent")
            let (data, response) = try await URLSession.shared.data(for: request)
            guard (response as? HTTPURLResponse)?.statusCode == 200, data.count <= 4 * 1024 * 1024 else {
                throw WeaveMacError.message("暂时无法读取更新列表，请稍后再试")
            }
            guard let current = AppVersion(Self.currentVersion) else { throw WeaveMacError.message("更新列表格式无效") }
            guard let found = try UpdateFeed.newest(in: data, above: current) else {
                checked()
                state = .upToDate
                return
            }
            release = found
            // A copy signed with another certificate, such as a trial build, is replaced by hand.
            guard Self.signingLeaf() == Self.releaseLeaf else {
                checked()
                state = .available(found.version)
                return
            }
            state = .downloading(found.version)
            prepared = try await Self.download(found)
            defaults.set(found.version, forKey: Self.stagedKey)
            checked()
            state = .ready(found.version)
        } catch {
            state = .failed(describe(error))
        }
    }

    func openReleasePage() {
        if let release { NSWorkspace.shared.open(release.page) }
    }

    /// Puts the verified app in place of this one and starts it again.
    func installAndRestart() {
        guard case let .ready(version) = state, let prepared else { return }
        let current = Bundle.main.bundleURL
        let parent = current.deletingLastPathComponent()
        do {
            guard Self.signingLeaf() == Self.releaseLeaf else {
                throw WeaveMacError.message("更新包的签名或版本不符，已丢弃")
            }
            try Self.verify(prepared, version: version)
            // A translocated or read-only copy cannot be replaced; the user moves the new one.
            guard !current.path.contains("/AppTranslocation/"), FileManager.default.isWritableFile(atPath: parent.path) else {
                NSWorkspace.shared.activateFileViewerSelecting([prepared])
                installationFailed(L("无法原地替换。请退出 Weave，把访达中选中的新版本拖进“应用程序”。"))
                return
            }
            let relaunch = Process()
            relaunch.executableURL = URL(fileURLWithPath: "/bin/sh")
            relaunch.arguments = ["-c", "while kill -0 \"$1\" 2>/dev/null; do sleep 0.2; done; exec /usr/bin/open \"$2\"",
                                  "sh", String(ProcessInfo.processInfo.processIdentifier), current.path]
            let recovery = try Self.replace(current, with: prepared, validate: { installed in
                try Self.verify(installed, version: version)
            }, launch: { try relaunch.run() })
            // Keep the previous app available outside the update staging area.
            let previous = Self.previousFolder
            if let _ = try? FileManager.default.createDirectory(at: previous, withIntermediateDirectories: true,
                                                                attributes: [.posixPermissions: 0o700]) {
                let path = previous.appendingPathComponent("Weave-\(Self.currentVersion).app", isDirectory: true)
                try? FileManager.default.moveItem(at: recovery, to: path)
            }
            defaults.removeObject(forKey: Self.stagedKey)
            NSApplication.shared.terminate(nil)
        } catch let error as CocoaError where error.code == .fileWriteNoPermission {
            installationFailed(L("系统拦下了更新。请在“设置 › 系统权限”里打开“App 管理”并允许 Weave，然后重试。"))
        } catch {
            installationFailed(describe(error))
        }
    }

    /// Keep the original until both verification at the new location and
    /// starting the relaunch helper have succeeded.
    static func replace(_ current: URL, with staged: URL, validate: (URL) throws -> Void,
                        launch: () throws -> Void) throws -> URL {
        let manager = FileManager.default
        let name = ".Weave-previous-\(UUID().uuidString).app"
        let previous = current.deletingLastPathComponent().appendingPathComponent(name, isDirectory: true)
        _ = try manager.replaceItemAt(current, withItemAt: staged, backupItemName: name,
                                      options: [.usingNewMetadataOnly, .withoutDeletingBackupItem])
        do {
            try validate(current)
            try launch()
            return previous
        } catch {
            _ = try manager.replaceItemAt(current, withItemAt: previous, options: [.usingNewMetadataOnly])
            throw error
        }
    }

    private static func download(_ release: UpdateFeed.Release) async throws -> URL {
        let root = Self.root
        if FileManager.default.fileExists(atPath: root.path) { try FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        let (temporary, response) = try await URLSession.shared.download(from: release.url)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw WeaveMacError.message("下载更新失败，请稍后再试")
        }
        let archive = root.appendingPathComponent("update.zip")
        try FileManager.default.moveItem(at: temporary, to: archive)
        return try await Task.detached(priority: .utility) {
            defer { try? FileManager.default.removeItem(at: archive) }
            let file = try FileHandle(forReadingFrom: archive)
            defer { try? file.close() }
            var hash = SHA256(), count = 0
            while let chunk = try file.read(upToCount: 256 * 1024), !chunk.isEmpty {
                count += chunk.count
                guard count <= release.size else { break }
                hash.update(data: chunk)
            }
            guard count == release.size, hash.finalize().map({ String(format: "%02x", $0) }).joined() == release.sha256 else {
                throw WeaveMacError.message("更新包校验失败，已丢弃")
            }
            let folder = root.appendingPathComponent("unpacked", isDirectory: true)
            var verified = false
            defer { if !verified { try? FileManager.default.removeItem(at: folder) } }
            _ = try BoundedCommand.run(executable: "/usr/bin/ditto", arguments: ["-x", "-k", archive.path, folder.path], timeout: 120)
            let app = folder.appendingPathComponent("Weave.app", isDirectory: true)
            try AppUpdater.verify(app, version: release.version)
            verified = true
            return app
        }.value
    }

    nonisolated static func verify(_ app: URL, version: String) throws {
        let failure = WeaveMacError.message("更新包的签名或版本不符，已丢弃")
        var code: SecStaticCode?
        var requirement: SecRequirement?
        let text = "identifier \"io.weave.client.macos\" and certificate leaf = H\"\(releaseLeaf)\""
        guard (try? app.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) == false,
              (try? app.deletingLastPathComponent().resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) == false,
              SecStaticCodeCreateWithPath(app as CFURL, [], &code) == errSecSuccess, let code,
              SecRequirementCreateWithString(text as CFString, [], &requirement) == errSecSuccess, let requirement,
              SecStaticCodeCheckValidity(code, SecCSFlags(rawValue: kSecCSCheckAllArchitectures | kSecCSStrictValidate | kSecCSCheckNestedCode), requirement) == errSecSuccess,
              let info = NSDictionary(contentsOf: app.appendingPathComponent("Contents/Info.plist")),
              info["CFBundleShortVersionString"] as? String == version,
              let new = AppVersion(version), let old = AppVersion(currentVersionValue), new > old else { throw failure }
    }

    private nonisolated static var currentVersionValue: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.0.0"
    }

    /// SHA-1 of the certificate this app is signed with; nil for ad-hoc or unsigned builds.
    nonisolated static func signingLeaf() -> String? {
        var running: SecCode?
        var code: SecStaticCode?
        var information: CFDictionary?
        guard SecCodeCopySelf([], &running) == errSecSuccess, let running,
              SecCodeCopyStaticCode(running, [], &code) == errSecSuccess, let code,
              SecCodeCopySigningInformation(code, SecCSFlags(rawValue: kSecCSSigningInformation), &information) == errSecSuccess,
              let certificates = (information as? [String: Any])?[kSecCodeInfoCertificates as String] as? [SecCertificate],
              let leaf = certificates.first else { return nil }
        return Insecure.SHA1.hash(data: SecCertificateCopyData(leaf) as Data).map { String(format: "%02x", $0) }.joined()
    }
}
