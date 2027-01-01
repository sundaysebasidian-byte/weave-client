import AppKit
import SwiftUI

/// The serif page title Android uses, with room for the page's own controls.
struct PageHeader<Trailing: View>: View {
    let title: String
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(alignment: .center, spacing: 14) {
            Text(L(title))
                .font(.custom("Songti SC", size: 34).weight(.bold))
                .foregroundStyle(Color.weaveCanvasInk)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("weave.page.header")
            Spacer(minLength: 12)
            trailing().environment(\.onPainting, WeavePalette.current.art != nil)
        }
    }
}

extension PageHeader where Trailing == EmptyView {
    init(title: String) { self.init(title: title) { EmptyView() } }
}

/// A page that scrolls, at most as wide as is comfortable to scan.
struct WeavePage<Content: View>: View {
    var lazyContent = false
    @ViewBuilder var content: () -> Content

    var body: some View {
        ScrollView {
            Group {
                if lazyContent { LazyVStack(alignment: .leading, spacing: 18) { content() } }
                else { VStack(alignment: .leading, spacing: 18) { content() } }
            }
                .frame(maxWidth: 780, alignment: .leading)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 28)
                .padding(.top, 8)
                .padding(.bottom, 28)
                .modifier(MonetHeaderTracking())
        }
        .coordinateSpace(name: MonetHeaderTracking.space)
    }
}

/// A raised card holding rows.
struct WeaveGroup<Content: View>: View {
    var title: String?
    var action: (title: String, run: () -> Void)?
    /// For lists the user grows: only the rows near the window are built.
    var growing = false
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if title != nil || action != nil {
                HStack {
                    if let title {
                        Text(L(title)).font(.system(size: 16, weight: .semibold)).foregroundStyle(Color.weaveInk)
                    }
                    Spacer()
                    if let action {
                        Button(action: action.run) {
                            Label(L(action.title), systemImage: "plus").font(.system(size: 13, weight: .medium))
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(Color.weaveInk)
                    }
                }
                .padding(.horizontal, 4)
            }
            Group {
                if growing { LazyVStack(spacing: 0) { content() } } else { VStack(spacing: 0) { content() } }
            }
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .weaveRaised(radius: 20)
        }
    }
}

struct WeaveRow<Leading: View, Trailing: View>: View {
    let title: String
    var subtitle: String?
    /// User data is shown as written; app copy is translated.
    var verbatim = false
    @ViewBuilder var leading: () -> Leading
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 13) {
            leading()
                .foregroundStyle(Color.weaveMuted)
                .frame(width: 26, height: 26)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim ? title : L(title))
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(Color.weaveInk)
                    .lineLimit(1)
                if let subtitle {
                    Text(verbatim ? subtitle : L(subtitle))
                        .font(.system(size: 12))
                        .foregroundStyle(Color.weaveMuted)
                        // App copy is an instruction and must be whole; user data stays compact.
                        .lineLimit(verbatim ? 2 : nil)
                        .fixedSize(horizontal: false, vertical: !verbatim)
                }
            }
            Spacer(minLength: 10)
            trailing()
        }
        .frame(minHeight: 46)
        .padding(.vertical, 3)
    }
}

extension WeaveRow where Leading == Image {
    init(_ symbol: String, _ title: String, subtitle: String? = nil, verbatim: Bool = false,
         @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(title: title, subtitle: subtitle, verbatim: verbatim, leading: { Image(systemName: symbol) }, trailing: trailing)
    }
}

/// The two or three way choice Android draws as one capsule.
struct WeaveSegments<Value: Hashable>: View {
    @Environment(\.onPainting) private var onPainting
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let values: [Value]
    let title: (Value) -> String
    let selected: Value
    let select: (Value) -> Void

    var body: some View {
        HStack(spacing: 2) {
            ForEach(values, id: \.self) { value in
                Button { select(value) } label: {
                    Text(L(title(value)))
                        .font(.system(size: 13, weight: value == selected ? .semibold : .regular))
                        .foregroundStyle(value == selected ? Color.weaveInk : Color.weaveMuted)
                        .padding(.horizontal, 14)
                        .frame(height: 30)
                        .background(value == selected ? Color.weavePrimaryContainer : .clear, in: Capsule())
                        .contentShape(Capsule())
                }
                .buttonStyle(WeaveTapFeedback())
                .animation(reduceMotion ? nil : .easeOut(duration: 0.14), value: selected)
                .accessibilityAddTraits(value == selected ? .isSelected : [])
            }
        }
        .padding(3)
        .background(onPainting ? Color.weavePaper : .weaveSurfaceVariant.opacity(0.6), in: Capsule())
        .fixedSize()
    }
}

struct WeaveIconButton: View {
    @Environment(\.onPainting) private var onPainting
    let symbol: String
    let label: String
    var destructive = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 13, weight: .medium))
                .foregroundStyle(destructive ? Color.weaveError : Color.weaveInk)
                .frame(width: 30, height: 30)
                .background(onPainting ? Color.weavePaper : .weaveSurfaceVariant.opacity(0.6), in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(WeaveTapFeedback())
        .help(L(label))
        .accessibilityLabel(L(label))
    }
}

/// Local press feedback: no global animation transaction, no timer and no
/// change to frame/hit geometry. Respect the system's Reduce Motion choice.
struct WeaveTapFeedback: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(enabled && configuration.isPressed ? 0.82 : 1)
            .scaleEffect(enabled && configuration.isPressed && !reduceMotion ? 0.985 : 1)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.10), value: configuration.isPressed)
    }
}

struct WeavePrimaryButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(Color.weaveOnPrimary)
            .padding(.horizontal, 18)
            .frame(height: 34)
            .background(Color.weavePrimary, in: Capsule())
            .opacity(!enabled ? 0.4 : configuration.isPressed ? 0.8 : 1)
            .scaleEffect(enabled && configuration.isPressed && !reduceMotion ? 0.985 : 1)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.10), value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == WeavePrimaryButtonStyle {
    static var weavePrimary: WeavePrimaryButtonStyle { WeavePrimaryButtonStyle() }
}

/// An empty card that says what to do.
struct WeaveEmpty: View {
    let text: String

    var body: some View {
        Text(L(text))
            .font(.system(size: 13))
            .foregroundStyle(Color.weaveMuted)
            .frame(maxWidth: .infinity, minHeight: 58, alignment: .leading)
    }
}

enum Bytes {
    static func text(_ bytes: UInt64) -> String {
        switch bytes {
        case ..<1024: "\(bytes) B"
        case ..<1_048_576: "\(bytes / 1024) KB"
        case ..<1_073_741_824: String(format: "%.1f MB", Double(bytes) / 1_048_576)
        default: String(format: "%.2f GB", Double(bytes) / 1_073_741_824)
        }
    }
}

/// Removes the number the core adds to nodes of additional subscriptions.
func displayNodeName(_ core: String) -> String {
    let parts = core.split(separator: "\u{203A}", maxSplits: 1, omittingEmptySubsequences: false)
    if parts.count == 2, Int(parts[0]) != nil { return ClashNodeNames.display(String(parts[1]).trimmingCharacters(in: .whitespaces)) }
    return ClashNodeNames.display(core)
}
