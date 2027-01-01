import AppKit
import SwiftUI

private struct UpdateAction: View {
    @ObservedObject var model: AppModel

    var body: some View {
        Group {
            switch model.updater.state {
            case .ready(let version):
                Button(L("重启并安装") + " " + version) { model.updater.installAndRestart() }
            case .available:
                Button(L("打开下载页")) { model.updater.openReleasePage() }
            case .downloading(let version):
                Text(L("正在下载 %@", version))
            case .checking:
                Text(L("正在检查"))
            default:
                if case .upToDate = model.updater.state { Text(L("已是最新版本")) }
                if case let .failed(reason) = model.updater.state { Text(reason).lineLimit(2) }
                Button(L("检查更新")) { Task { await model.updater.check() } }
            }
        }
        .disabled(model.preferences.locked)
    }
}

extension AppModel {
    var compactExit: String {
        if let id = routing.mainGroup, let group = routing.groups.first(where: { $0.id == id }) { return group.name }
        guard let node = selectedNodeName else { return L("自动选择") }
        return selectedSubscription?.settings.aliases[node] ?? ClashNodeNames.display(node)
    }
}

private struct CompactPower: View {
    @ObservedObject var model: AppModel
    let presentation: ConnectionPresentation

    var body: some View {
        Button(L(presentation.action)) { model.toggleConnection() }
            .disabled(!presentation.canToggle)
            .accessibilityHint(L(presentation.disabledReason ?? ""))
            .help(L(presentation.disabledReason ?? presentation.action))
    }
}

/// Same session and trust boundary as the main window. This is an in-app
/// floating utility window, with no shared container or extension entitlement.
struct MiniStatus: View {
    @ObservedObject var model: AppModel
    @ObservedObject var exit: LiveMeter.ExitStatus
    @ObservedObject var manager: CoreServiceManager
    let openMain: @MainActor () -> Void

    init(model: AppModel, openMain: @escaping @MainActor () -> Void = {}) {
        self.openMain = openMain
        _model = ObservedObject(wrappedValue: model)
        _exit = ObservedObject(wrappedValue: model.core.live.exit)
        _manager = ObservedObject(wrappedValue: model.core.serviceManager)
    }

    var body: some View {
        let presentation = model.connectionPresentation(latency: exit.latency)
        VStack(alignment: .leading, spacing: 12) {
            if model.preferences.locked {
                Label(L("Weave 已上锁"), systemImage: "lock")
            } else {
                HStack {
                    Text(L(presentation.headline)).font(.headline).lineLimit(2)
                    Spacer()
                    CompactPower(model: model, presentation: presentation).buttonStyle(.borderedProminent)
                }
                if let note = presentation.note { Text(L(note)).font(.callout).fixedSize(horizontal: false, vertical: true) }
                if let reason = presentation.disabledReason { Text(L(reason)).font(.callout) }
                if model.core.state.isConnected {
                    Text(model.reconnectNeeded ? L("设置已改动，重新连接后生效") : model.compactExit)
                        .lineLimit(2).truncationMode(.middle)
                    LiveRates(live: model.core.live).monospacedDigit()
                        .background(MiniVisibility(live: model.core.live))
                    if model.reconnectNeeded {
                        Button(L("重新连接")) { model.reconnect() }
                            .disabled(manager.busy || model.nodeCacheLoading || model.selectionIssue != nil)
                    }
                } else if model.core.state == .failed {
                    Text(L(model.core.message)).lineLimit(3).help(L(model.core.message))
                }
                if model.core.blocking && !model.core.state.isConnected {
                    Text(L("断网保护生效中：除本地网络外已暂停联网"))
                }
            }
            HStack {
                Button(L("打开 Weave")) {
                    openMain()
                }
                Spacer()
                if !model.preferences.locked, case .ready = model.updater.state { UpdateAction(model: model) }
            }
        }
        .padding(16)
        .frame(width: 328, alignment: .leading)
        .environment(\.layoutDirection, model.preferences.language == .ar ? .rightToLeft : .leftToRight)
        .background(FloatingWindow())
    }

    private struct FloatingWindow: NSViewRepresentable {
        final class Probe: NSView {
            override func viewDidMoveToWindow() {
                super.viewDidMoveToWindow()
                window?.level = .floating
            }
        }
        func makeNSView(context: Context) -> Probe { Probe() }
        func updateNSView(_ view: Probe, context: Context) {}
    }

    private struct MiniVisibility: NSViewRepresentable {
        let live: LiveMeter
        final class Probe: NSView {
            weak var live: LiveMeter?
            override func viewDidMoveToWindow() {
                super.viewDidMoveToWindow()
                let center = NotificationCenter.default
                center.removeObserver(self)
                guard let window else { stopped(); return }
                center.addObserver(self, selector: #selector(changed), name: NSWindow.didChangeOcclusionStateNotification, object: window)
                center.addObserver(self, selector: #selector(stopped), name: NSWindow.willCloseNotification, object: window)
                changed()
            }
            @objc func changed() { live?.watch(.mini, window?.occlusionState.contains(.visible) == true) }
            @objc func stopped() { live?.watch(.mini, false) }
        }
        func makeNSView(context: Context) -> Probe {
            let probe = Probe()
            probe.live = live
            return probe
        }
        func updateNSView(_ view: Probe, context: Context) {}
        static func dismantleNSView(_ view: Probe, coordinator: ()) { view.stopped() }
    }
}

private struct LiveRates: View {
    @ObservedObject var live: LiveMeter

    var body: some View {
        Text("↓ \(HomeDisplay.rate(live.reading.download))  ↑ \(HomeDisplay.rate(live.reading.upload))")
    }
}

