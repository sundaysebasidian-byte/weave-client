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
    var accessibilityID: String {
        switch self {
        case .connection: "connection"
        case .routes: "routes"
        case .subscriptions: "subscriptions"
        case .transfer: "transfer"
        case .diagnostics: "diagnostics"
        case .settings: "settings"
        }
    }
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
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ViewBuilder let content: () -> Content

    var body: some View {
        HStack(spacing: 0) {
            rail
                .padding(8)
                .ignoresSafeArea(.container, edges: .top)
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
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 7) {
                WeaveIconView(icon: .mark, size: 26)
                Text("Weave")
                    .font(.system(size: 21, weight: .semibold))
                    .tracking(-0.6)
            }
            .foregroundStyle(Color.weaveInk)
            .padding(.horizontal, 10)
            .padding(.top, 44)
            .padding(.bottom, 22)
            ForEach(MacDestination.allCases) { item in
                let selected = destination == item
                Button {
                    withAnimation(reduceMotion ? nil : .easeOut(duration: 0.15)) { destination = item }
                } label: {
                    HStack(spacing: 14) {
                        WeaveIconView(icon: item.icon)
                        // Long words in some languages shrink instead of breaking.
                        Text(L(item.rawValue))
                            .font(.system(size: 14, weight: selected ? .semibold : .regular))
                            .lineLimit(1)
                            .minimumScaleFactor(0.75)
                        Spacer(minLength: 0)
                    }
                    .foregroundStyle(selected ? Color.weaveInk : Color.weaveMuted)
                    .padding(.horizontal, 12)
                    .frame(height: 48)
                    .background(selected ? Color.weavePrimaryContainer : .clear,
                                in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .contentShape(Rectangle())
                }
                .buttonStyle(WeaveTapFeedback())
                .animation(reduceMotion ? nil : .easeOut(duration: 0.14), value: selected)
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("weave.navigation." + item.accessibilityID)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .frame(width: 196)
        .frame(maxHeight: .infinity)
        .weaveRaised(radius: 20)
    }
}

/// Lets the page run to the top of the window, with the window buttons resting on the rail.
struct WeaveWindowChrome: NSViewRepresentable {
    final class Probe: NSView {
        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            let center = NotificationCenter.default
            center.removeObserver(self)
            guard let window else { return }
            center.addObserver(self, selector: #selector(occlusionChanged), name: NSWindow.didChangeOcclusionStateNotification, object: window)
            center.addObserver(self, selector: #selector(windowClosed), name: NSWindow.willCloseNotification, object: window)
            WindowPresence.shared.mainWindow = window
            WindowPresence.shared.shown(true)
            center.addObserver(self, selector: #selector(restyle), name: NSWindow.didBecomeKeyNotification, object: window)
            style(window)
            // SwiftUI finishes setting the window up after its content arrived.
            DispatchQueue.main.async { [weak self] in self?.restyle() }
        }

        @objc private func restyle() {
            guard let window, !window.titlebarAppearsTransparent || window.titleVisibility != .hidden else { return }
            style(window)
        }

        private func style(_ window: NSWindow) {
            window.styleMask.insert(.fullSizeContentView)
            window.titlebarAppearsTransparent = true
            window.titleVisibility = .hidden
            // An empty unified toolbar moves the window buttons down, clear of the rail's corner.
            if window.toolbar == nil { window.toolbar = NSToolbar() }
            window.toolbarStyle = .unified
            window.titlebarSeparatorStyle = .none
        }

        @objc private func occlusionChanged() {
            WindowPresence.shared.shown(window?.occlusionState.contains(.visible) == true)
            restyle()
        }

        @objc private func windowClosed() { WindowPresence.shared.close() }
    }

    func makeNSView(context: Context) -> Probe { Probe() }
    func updateNSView(_ view: Probe, context: Context) {}
}
