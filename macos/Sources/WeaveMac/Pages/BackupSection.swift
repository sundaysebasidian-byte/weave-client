import AppKit
import SwiftUI
import UniformTypeIdentifiers
import WeaveCoreRuntime

/// Backups use Android's encrypted format, as files or in a WebDAV folder.
struct BackupSection: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var exporting = false
    @State private var opening: OpenedBackup?
    @State private var configuring = false
    @State private var choosingRemote = false
    @State private var busy = false
    @State private var message = ""
    @State private var failed = false

    var body: some View {
        WeaveGroup(title: "备份与还原") {
            WeaveRow("square.and.arrow.up", "导出备份", subtitle: "订阅和分流设置，用密码加密，手机版也能读") {
                Button(L("导出")) { exporting = true }
            }
            WeaveRow("square.and.arrow.down", "从备份还原", subtitle: "支持本机和手机版导出的备份") {
                Button(L("选择文件"), action: chooseFile)
            }
            WeaveRow(title: "WebDAV", subtitle: webDAVStatus, verbatim: true) {
                Image(systemName: "externaldrive.connected.to.line.below")
            } trailing: {
                if busy { ProgressView().controlSize(.small) }
                if !model.webDAVSettings.address.isEmpty {
                    Button(L("立即备份"), action: backUpNow).disabled(busy)
                    Button(L("还原")) { choosingRemote = true }.disabled(busy)
                }
                Button(L("设置")) { configuring = true }
            }
            if !message.isEmpty {
                SheetNote(text: message, failed: failed, done: !failed).padding(.bottom, 8).transition(.opacity)
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.25), value: message)
        .sheet(isPresented: $exporting) { ExportSheet { note("备份已导出") }.environmentObject(model) }
        .sheet(item: $opening) { RestoreSheet(opened: $0) { note("备份已还原") }.environmentObject(model) }
        .sheet(isPresented: $configuring) { WebDAVSheet().environmentObject(model) }
        .sheet(isPresented: $choosingRemote) {
            RemoteBackupSheet { data in opening = OpenedBackup(data: data) }.environmentObject(model)
        }
    }

    private func note(_ done: String) {
        failed = false
        message = L(done)
    }

    private var webDAVStatus: String {
        let settings = model.webDAVSettings
        if settings.address.isEmpty { return L("未设置") }
        guard let date = model.lastWebDAVBackup else { return L(settings.automatic ? "自动备份已开启" : "尚未备份") }
        return L("上次备份 %@", date.formatted(date: .abbreviated, time: .shortened))
    }

    private func chooseFile() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [UTType(filenameExtension: BackupCodec.fileExtension) ?? .data]
        panel.canChooseDirectories = false
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            guard size <= BackupCodec.maxBytes else { throw WeaveMacError.message("备份文件过大") }
            opening = OpenedBackup(data: try Data(contentsOf: url))
        } catch {
            failed = true
            message = describe(error)
        }
    }

    private func backUpNow() {
        busy = true
        message = ""
        Task {
            defer { busy = false }
            do {
                try await model.uploadWebDAVBackup(force: true)
                note("已备份到 WebDAV")
            } catch {
                failed = true
                message = describe(error)
            }
        }
    }
}

struct OpenedBackup: Identifiable {
    let id = UUID()
    let data: Data
}

private struct PassphraseField: View {
    let prompt: String
    @Binding var text: String

    var body: some View {
        SecureField(prompt, text: $text)
            .modifier(WeaveFieldStyle())
    }
}

private struct ExportSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let exported: () -> Void
    @State private var passphrase = ""
    @State private var again = ""
    @State private var problem: String?
    @State private var busy = false

    var body: some View {
        SheetFrame(title: "导出备份", busy: busy) {
            PassphraseField(prompt: L("备份密码（至少 8 个字符）"), text: $passphrase)
            PassphraseField(prompt: L("再输入一次"), text: $again)
            Text(L("密码无法找回。在手机上还原会替换分流设置，手机里的应用分流会被清空。"))
                .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                if busy { ProgressView().controlSize(.small) }
                Spacer()
                Button(L("导出"), action: export)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(busy || passphrase.count < BackupCodec.minimumPassphrase)
            }
        }
    }

    private func export() {
        guard passphrase == again else {
            problem = L("两次密码不一致")
            return
        }
        let panel = NSSavePanel()
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyyMMdd-HHmm"
        panel.nameFieldStringValue = "weave-\(formatter.string(from: Date())).\(BackupCodec.fileExtension)"
        guard panel.runModal() == .OK, let url = panel.url else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let data = try await model.exportBackup(passphrase: passphrase)
                try data.write(to: url, options: .atomic)
                exported()
                dismiss()
            } catch {
                problem = describe(error)
            }
        }
    }
}

private struct RestoreSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let opened: OpenedBackup
    let restored: () -> Void
    @State private var passphrase = ""
    @State private var content: BackupContent?
    @State private var problem: String?
    @State private var busy = false

    var body: some View {
        SheetFrame(title: "从备份还原") {
            if let content {
                summary(content)
            } else {
                PassphraseField(prompt: L("备份密码"), text: $passphrase)
            }
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            footer
        }
    }

    // Separate from `body`, which the compiler cannot type-check in one piece.
    @ViewBuilder private func summary(_ content: BackupContent) -> some View {
        let counts: String = L("订阅 %@ 个 · 分流规则 %@ 条 · 规则集 %@ 个 · 策略组 %@ 个",
                               content.subscriptions.count, content.routing.rules.count,
                               content.routing.ruleSets.count, content.routing.groups.count)
        Text(content.createdAt.formatted(date: .long, time: .shortened))
            .font(.system(size: 13)).foregroundStyle(Color.weaveMuted)
        Text(counts).font(.system(size: 14, weight: .medium)).foregroundStyle(Color.weaveInk)
        if content.skipped > 0 {
            Text(L("有 %@ 项这台 Mac 用不了，会跳过", content.skipped))
                .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
        }
        Text(L("现在的订阅和分流设置会被替换。"))
            .font(.system(size: 12)).foregroundStyle(Color.weaveError)
    }

    private var footer: some View {
        HStack {
            if busy { ProgressView().controlSize(.small) }
            Spacer()
            if content == nil {
                Button(L("继续"), action: open)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(busy || passphrase.isEmpty)
            } else {
                Button(L("还原"), action: restore)
                    .buttonStyle(.weavePrimary)
                    .disabled(busy)
            }
        }
    }

    private func open() {
        busy = true
        problem = nil
        Task {
            defer { busy = false }
            do { content = try await model.openBackup(opened.data, passphrase: passphrase) }
            catch { problem = describe(error) }
        }
    }

    private func restore() {
        guard let content else { return }
        do {
            try model.restoreBackup(content)
            restored()
            dismiss()
        } catch {
            problem = describe(error)
        }
    }
}

private struct WebDAVSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var settings = WebDAVSettings()
    @State private var password = ""
    @State private var passphrase = ""
    @State private var problem: String?

    var body: some View {
        SheetFrame(title: "WebDAV") {
            SheetField(prompt: "https://dav.example.com/weave/", text: $settings.address, monospaced: true)
            SheetField(prompt: L("账号"), text: $settings.user)
            PassphraseField(prompt: L("密码"), text: $password)
            PassphraseField(prompt: L("备份密码（至少 8 个字符）"), text: $passphrase)
            SheetChoice(title: "自动备份（有改动时，最多每 6 小时一次）") {
                Toggle(L("自动备份已开启"), isOn: $settings.automatic).labelsHidden().controlSize(.small)
            }
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            HStack {
                if !model.webDAVSettings.address.isEmpty {
                    Button(L("停用")) { remove() }
                }
                Spacer()
                Button(L("保存"), action: save)
                    .buttonStyle(.weavePrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(settings.address.isEmpty)
            }
        }
        .onAppear {
            settings = model.webDAVSettings
            password = SecretStore().read("webdav-password")
            passphrase = SecretStore().read("webdav-passphrase")
        }
    }

    private func save() {
        do {
            try model.saveWebDAV(settings, password: password, passphrase: passphrase)
            dismiss()
        } catch {
            problem = describe(error)
        }
    }

    private func remove() {
        do {
            try model.removeWebDAV()
            dismiss()
        } catch {
            problem = describe(error)
        }
    }
}

private struct RemoteBackupSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let open: (Data) -> Void
    @State private var names: [String]?
    @State private var problem: String?
    @State private var busy = false
    @State private var downloading: Task<Void, Never>?

    var body: some View {
        SheetFrame(title: "从 WebDAV 还原") {
            if let names {
                if names.isEmpty { WeaveEmpty(text: "这个文件夹里还没有备份") }
                ScrollView {
                    VStack(alignment: .leading, spacing: 4) {
                        ForEach(names.prefix(50), id: \.self) { name in
                            Button { download(name) } label: {
                                HStack {
                                    Text(title(name)).font(.system(size: 13))
                                    Spacer()
                                    Image(systemName: "chevron.right").font(.system(size: 11))
                                }
                                .foregroundStyle(Color.weaveInk)
                                .padding(.horizontal, 10)
                                .frame(height: 32)
                                .weaveHover(radius: 8)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(WeaveTapFeedback())
                            .disabled(busy)
                        }
                    }
                }
                .frame(height: names.isEmpty ? 0 : 220)
            }
            if let problem { Text(problem).font(.system(size: 12)).foregroundStyle(Color.weaveError) }
            if busy || (names == nil && problem == nil) { ProgressView().controlSize(.small) }
        }
        .task {
            do { names = try await model.webDAVClient().list() }
            catch { problem = describe(error) }
        }
        // Closed while it downloads means never mind; the next sheet must not open by itself.
        .onDisappear { downloading?.cancel() }
    }

    /// The time is the middle part of the file name.
    private func title(_ name: String) -> String {
        let millis = name.split(separator: "-").dropFirst().first.flatMap { Double($0) } ?? 0
        return Date(timeIntervalSince1970: millis / 1000).formatted(date: .abbreviated, time: .standard)
    }

    private func download(_ name: String) {
        busy = true
        problem = nil
        downloading = Task {
            defer { busy = false }
            do {
                let data = try await model.webDAVClient().download(name)
                try Task.checkCancellation()
                let open = open
                dismiss()
                Task {
                    // Let this sheet close before the next one opens.
                    try? await Task.sleep(for: .milliseconds(400))
                    open(data)
                }
            } catch {
                if !Task.isCancelled { problem = describe(error) }
            }
        }
    }
}
