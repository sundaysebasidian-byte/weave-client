import AppKit
import SwiftUI

enum MacDestination: String, CaseIterable, Identifiable {
    case connection = "连接"
    case routes = "分流"
    case subscriptions = "订阅"
    case transfer = "互传"
    case diagnostics = "检测"
    case settings = "设置"

    var id: String { rawValue }
    var icon: WeaveIcon {
        switch self {
        case .connection: .home
        case .routes: .routes
        case .subscriptions: .subscriptions
        case .transfer: .transfer
        case .diagnostics: .diagnostics
        case .settings: .settings
        }
    }
}

/// The window: Android's navigation turned into a rail on the left, the page beside it.
struct WeaveShell<Content: View>: View {
    @Binding var destination: MacDestination
    /// Set while a new version waits for a restart.
    var showUpdate: (() -> Void)?
    @ViewBuilder let content: () -> Content
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var selection

    private var painted: Bool { WeavePalette.current.art != nil }

    var body: some View {
        HStack(spacing: 0) {
            // A painting runs behind the whole window, so there the rail is a sheet lying on it.
            if painted {
                rail.weaveRaised(radius: 18).padding(8).ignoresSafeArea(.container, edges: .top)
            } else {
                rail
                    .background { Color.weaveRail.ignoresSafeArea() }
                    .overlay(alignment: .trailing) { Color.weaveInk.opacity(0.07).frame(width: 1).ignoresSafeArea() }
                    .ignoresSafeArea(.container, edges: .top)
            }
            content()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background {
            if let art = WeavePalette.current.art {
                MonetBackdrop(art: art, page: destination).ignoresSafeArea()
            } else {
                Color.weaveCanvas.ignoresSafeArea()
            }
        }
    }

    private var rail: some View {
        VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 8) {
                WeaveIconView(icon: .mark, size: 24)
                Text("Weave")
                    .font(.system(size: 20, weight: .semibold))
                    .tracking(-0.5)
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.horizontal, 10)
            .padding(.top, painted ? 46 : 54)
            .padding(.bottom, 16)
            ForEach(MacDestination.allCases) { item in
                Button { destination = item } label: {
                    RailRow(item: item, selected: destination == item, selection: selection)
                }
                .buttonStyle(WeaveTapFeedback())
                .accessibilityAddTraits(destination == item ? .isSelected : [])
            }
            Spacer(minLength: 0)
            if let showUpdate {
                Button(action: showUpdate) { UpdateCard() }
                    .buttonStyle(WeaveTapFeedback())
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.26), value: destination)
        .animation(reduceMotion ? nil : .snappy(duration: 0.3), value: showUpdate != nil)
        .padding(.horizontal, 10)
        .padding(.bottom, 10)
        .frame(width: painted ? 196 : 204)
        .frame(maxHeight: .infinity)
    }
}

/// A soft wash lies behind the chosen row and slides to the next one.
private struct RailRow: View {
    let item: MacDestination
    let selected: Bool
    let selection: Namespace.ID
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var hovering = false

    var body: some View {
        HStack(spacing: 11) {
            WeaveIconView(icon: item.icon, size: 19, filled: selected)
                .foregroundStyle(selected ? Color.weaveAccent : .weaveMuted)
            // Long words in some languages shrink instead of breaking.
            Text(L(item.rawValue))
                .font(.system(size: 14, weight: .medium))
                .lineLimit(1)
                .minimumScaleFactor(0.75)
                .foregroundStyle(Color.weaveInk)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 11)
        .frame(height: 36)
        .background {
            let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
            if selected {
                shape.fill(Color.weaveSelection).matchedGeometryEffect(id: "rail", in: selection)
            } else {
                shape.fill(Color.weaveInk.opacity(hovering ? 0.05 : 0))
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: hovering)
            }
        }
        .contentShape(Rectangle())
        .onHover { hovering = $0 }
    }
}

private struct UpdateCard: View {
    var body: some View {
        HStack(spacing: 4) {
            VStack(alignment: .leading, spacing: 2) {
                Text(L("新版已备好")).font(.system(size: 12, weight: .semibold)).foregroundStyle(Color.weaveInk)
                Text(L("重启即可更新")).font(.system(size: 11)).foregroundStyle(Color.weaveMuted)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.75)
            Spacer(minLength: 0)
            WeaveStrands(stage: .woven, active: false, home: false).frame(width: 64, height: 38)
        }
        .padding(.leading, 12)
        .padding(.trailing, 4)
        .padding(.vertical, 6)
        .weaveHover(radius: 12, resting: WeavePalette.current.art == nil ? .weavePaper : .weaveHover)
        .contentShape(Rectangle())
    }
}

/// Lets the page run to the top of the window, with the window buttons resting on the rail.
struct WeaveWindowChrome: NSViewRepresentable {
    var presence = WindowPresence.shared

    static func style(_ window: NSWindow) {
        window.styleMask.insert(.fullSizeContentView)
        window.titlebarAppearsTransparent = true
        window.titleVisibility = .hidden
        // An empty unified toolbar moves the window buttons down, clear of the rail's corner.
        if window.toolbar == nil { window.toolbar = NSToolbar() }
        window.toolbarStyle = .unified
        window.titlebarSeparatorStyle = .none
    }

    final class Probe: NSView {
        var presence = WindowPresence.shared

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            let center = NotificationCenter.default
            center.removeObserver(self)
            guard let window else { return }
            center.addObserver(self, selector: #selector(occlusionChanged), name: NSWindow.didChangeOcclusionStateNotification, object: window)
            center.addObserver(self, selector: #selector(windowClosed), name: NSWindow.willCloseNotification, object: window)
            presence.mainWindow = window
            presence.shown(true)
            center.addObserver(self, selector: #selector(restyle), name: NSWindow.didBecomeKeyNotification, object: window)
            WeaveWindowChrome.style(window)
        }

        @objc private func restyle() {
            guard let window, !window.titlebarAppearsTransparent || window.titleVisibility != .hidden else { return }
            WeaveWindowChrome.style(window)
        }

        @objc private func occlusionChanged() {
            // A window on its way out has no say once the next one is up.
            guard let window, presence.mainWindow === window else { return }
            // Word that it could be seen may come late, when it has already closed.
            presence.shown(window.isVisible && window.occlusionState.contains(.visible))
            restyle()
        }

        @objc private func windowClosed() {
            if presence.mainWindow === window { presence.close() }
        }
    }

    func makeNSView(context: Context) -> Probe {
        let probe = Probe()
        probe.presence = presence
        return probe
    }
    func updateNSView(_ view: Probe, context: Context) {}
}
