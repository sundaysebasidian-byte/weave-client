import AppKit
import SwiftUI

/// Same session and trust boundary as the main window. This is an in-app
/// floating utility window, with no shared container or extension entitlement.
struct MiniStatus: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject var model: AppModel
    @ObservedObject var exit: LiveMeter.ExitStatus
    @ObservedObject var manager: CoreServiceManager

    init(model: AppModel) {
        _model = ObservedObject(wrappedValue: model)
        _exit = ObservedObject(wrappedValue: model.core.live.exit)
        _manager = ObservedObject(wrappedValue: model.core.serviceManager)
    }

    var body: some View {
        let presentation = model.connectionPresentation(latency: exit.latency)
        let connected = model.core.state.isConnected
        VStack(alignment: .leading, spacing: 10) {
            if model.preferences.locked {
                HStack {
                    Text(L("Weave 已上锁")).font(.custom("Songti SC", size: 22).weight(.bold))
                    Spacer()
                    openButton
                }
            } else {
                HStack(alignment: .top, spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(L(presentation.headline)).font(.custom("Songti SC", size: 22).weight(.bold)).lineLimit(2)
                        Text(detail(presentation))
                            .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                            .lineLimit(2).truncationMode(.middle)
                            .help(model.core.state == .failed ? L(model.core.message) : "")
                    }
                    Spacer(minLength: 0)
                    Button { model.toggleConnection() } label: {
                        Image(systemName: presentation.canStop ? "stop.fill" : "power")
                            .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(Color.weaveOnPrimary)
                            .frame(width: 38, height: 38)
                            .background(Color.weavePrimary, in: Circle())
                            .contentShape(Circle())
                    }
                    .buttonStyle(WeaveTapFeedback())
                    .disabled(!presentation.canToggle)
                    .help(L(presentation.disabledReason ?? presentation.action))
                    .accessibilityLabel(L(presentation.action))
                }
                WeaveStrands(stage: HomeDisplay(state: presentation.state).stage, parted: exit.latency == .failed, home: false)
                    .frame(height: 62)
                if let note = presentation.note { SheetNote(text: L(note)) }
                if model.core.blocking && !connected { SheetNote(text: L("断网保护生效中：除本地网络外已暂停联网")) }
                HStack(spacing: 8) {
                    if connected {
                        LiveRates(live: model.core.live).monospacedDigit()
                            .font(.system(size: 12)).foregroundStyle(Color.weaveMuted)
                            .background(MiniVisibility(live: model.core.live))
                    }
                    Spacer(minLength: 0)
                    if connected, model.reconnectNeeded {
                        Button(L("重新连接")) { model.reconnect() }
                            .disabled(manager.busy || model.nodeCacheLoading || model.selectionIssue != nil)
                    } else if case let .ready(version) = model.updater.state {
                        Button(L("重启并安装") + " " + version) { model.updater.installAndRestart() }
                    }
                    openButton
                }
            }
        }
        .buttonStyle(.weaveSoft)
        .foregroundStyle(Color.weaveInk)
        .padding(16)
        .frame(width: 328, alignment: .leading)
        .background(Color.weavePaper)
        .background(FloatingWindow())
    }

    private func detail(_ presentation: ConnectionPresentation) -> String {
        if model.core.state.isConnected {
            return model.reconnectNeeded ? L("设置已改动，重新连接后生效") : model.compactExit
        }
        if model.core.state == .failed { return L(model.core.message) }
        return L(presentation.disabledReason ?? "准备就绪")
    }

    private var openButton: some View {
        WeaveIconButton(symbol: "macwindow", label: "打开 Weave") { WindowPresence.shared.open() }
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
