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
    @ViewBuilder var content: () -> Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) { content() }
                .frame(maxWidth: 780, alignment: .leading)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 36)
                .padding(.top, 8)
                .padding(.bottom, 28)
                .modifier(MonetHeaderTracking())
        }
        .coordinateSpace(name: MonetHeaderTracking.space)
        .buttonStyle(.weaveSoft)
    }
}

/// A raised card holding rows.
struct WeaveGroup<Content: View>: View {
    var title: String?
    /// For lists the user grows: only the rows near the window are built.
    var growing = false
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let title {
                Text(L(title)).font(.system(size: 14, weight: .semibold)).foregroundStyle(Color.weaveInk)
                    .padding(.horizontal, 4)
            }
            Group {
                if growing { LazyVStack(spacing: 0) { content() } } else { VStack(spacing: 0) { content() } }
            }
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .weaveRaised(radius: 16)
        }
    }
}

struct WeaveRow<Leading: View, Trailing: View>: View {
    let title: String
    var subtitle: String?
    /// User data is shown as written; app copy is translated.
    var verbatim = false
    /// Draws the thread that ties a row to an exit of its own.
    var threaded = false
    /// Belongs to the row above it.
    var nested = false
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
            if threaded { WeaveThread().frame(minWidth: 16) } else { Spacer(minLength: 10) }
            trailing()
        }
        .frame(minHeight: 46)
        .padding(.vertical, 3)
        .padding(.leading, nested ? 39 : 0)
    }
}

extension WeaveRow where Leading == Image {
    init(_ symbol: String, _ title: String, subtitle: String? = nil, verbatim: Bool = false, threaded: Bool = false,
         @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(title: title, subtitle: subtitle, verbatim: verbatim, threaded: threaded, leading: { Image(systemName: symbol) }, trailing: trailing)
    }
}

/// Drawn from the row towards its exit when the exit is chosen.
struct WeaveThread: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.layoutDirection) private var direction
    @State private var drawn = false

    var body: some View {
        Capsule()
            .fill(Color.weaveAccent.opacity(0.45))
            .frame(height: 1.4)
            .scaleEffect(x: drawn || reduceMotion ? 1 : 0, anchor: direction == .rightToLeft ? .trailing : .leading)
            .onAppear { withAnimation(reduceMotion ? nil : .easeOut(duration: 0.35)) { drawn = true } }
            .accessibilityHidden(true)
    }
}

/// The two or three way choice Android draws as one capsule. The chosen tile slides.
struct WeaveSegments<Value: Hashable>: View {
    @Environment(\.onPainting) private var onPainting
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var scheme
    @Namespace private var tiles
    let values: [Value]
    let title: (Value) -> String
    let selected: Value
    let select: (Value) -> Void

    var body: some View {
        HStack(spacing: 2) {
            ForEach(values, id: \.self) { value in
                Button { select(value) } label: {
                    Text(L(title(value)))
                        .font(.system(size: 13, weight: .medium))
                        .lineLimit(1)
                        .foregroundStyle(value == selected ? Color.weaveInk : Color.weaveMuted)
                        .padding(.horizontal, 14)
                        .frame(height: 28)
                        .background {
                            if value == selected {
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .fill(onPainting ? Color.weaveSelection : scheme == .dark ? .weavePrimaryContainer : .weavePaper)
                                    .matchedGeometryEffect(id: "chosen", in: tiles)
                            }
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(WeaveTapFeedback())
                .accessibilityAddTraits(value == selected ? .isSelected : [])
            }
        }
        .animation(reduceMotion ? nil : .snappy(duration: 0.22), value: selected)
        .padding(3)
        .background(onPainting ? Color.weavePaper : .weaveInk.opacity(0.06), in: RoundedRectangle(cornerRadius: 11, style: .continuous))
        .fixedSize()
    }
}

/// A choice from a short list, shown as the chip the exits use.
struct WeaveMenu<Value: Hashable>: View {
    let label: String
    let values: [Value]
    let selected: Value
    /// Already in the user's language.
    let title: (Value) -> String
    let select: (Value) -> Void

    var body: some View {
        Menu {
            ForEach(values, id: \.self) { value in
                Toggle(title(value), isOn: Binding(get: { value == selected }, set: { _ in select(value) }))
            }
        } label: {
            AtMost(width: 260) { WeaveChip(text: title(selected)) }
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .fixedSize()
        .accessibilityLabel(L(label))
        .accessibilityValue(title(selected))
    }
}

/// Takes the width its content wants, up to a limit, where `frame(maxWidth:)` would fill it.
struct AtMost: Layout {
    let width: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        subviews.first?.sizeThatFits(ProposedViewSize(width: min(proposal.width ?? width, width), height: proposal.height)) ?? .zero
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(bounds.size))
    }
}

struct WeaveChip: View {
    let text: String
    var chosen = false
    var missing = false

    var body: some View {
        HStack(spacing: 6) {
            if missing { Image(systemName: "exclamationmark.triangle") }
            Text(text).lineLimit(1).truncationMode(.middle)
            Image(systemName: "chevron.up.chevron.down").font(.system(size: 9, weight: .semibold)).foregroundStyle(Color.weaveMuted)
        }
        .font(.system(size: 13, weight: .medium))
        .foregroundStyle(missing ? Color.weaveError : Color.weaveInk)
        .padding(.horizontal, 12)
        .frame(height: 30)
        .weaveHover(radius: 9, resting: chosen ? .weaveSelection : .weaveHover)
        .contentShape(Rectangle())
    }
}

/// Answers the pointer with a wash, on top of whatever the control rests on.
private struct HoverWash: ViewModifier {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let radius: CGFloat
    let resting: Color
    @State private var hovering = false

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        content
            .background {
                shape.fill(resting)
                    .overlay(shape.fill(Color.weaveInk.opacity(hovering && enabled ? 0.06 : 0)))
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: hovering)
            }
            .onHover { hovering = $0 }
    }
}

extension View {
    func weaveHover(radius: CGFloat, resting: Color = .clear) -> some View { modifier(HoverWash(radius: radius, resting: resting)) }
}

struct WeaveIconButton: View {
    @Environment(\.onPainting) private var onPainting
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let symbol: String
    let label: String
    var destructive = false
    /// Shows a tick for a moment, where nothing else on screen changes.
    var confirms = false
    let action: () -> Void
    @State private var done = 0
    @State private var ticked = false
    @State private var hovering = false

    var body: some View {
        Button {
            action()
            if confirms { done += 1 }
        } label: {
            Image(systemName: ticked ? "checkmark" : symbol)
                .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                .font(.system(size: 13, weight: .medium))
                .foregroundStyle(ticked ? Color.weaveGood : destructive && hovering ? .weaveError : .weaveMuted)
                .frame(width: 30, height: 30)
                .weaveHover(radius: 9, resting: onPainting ? .weavePaper : .clear)
                .contentShape(Rectangle())
        }
        .buttonStyle(WeaveTapFeedback())
        .onHover { hovering = $0 }
        .help(L(label))
        .accessibilityLabel(L(label))
        .task(id: done) {
            guard done > 0 else { return }
            ticked = true
            try? await Task.sleep(for: .seconds(1.4))
            if !Task.isCancelled { ticked = false }
        }
    }
}

/// Local press feedback: no global animation transaction, no timer and no
/// change to frame/hit geometry. Respect the system's Reduce Motion choice.
struct WeaveTapFeedback: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(!enabled ? 0.4 : configuration.isPressed ? 0.75 : 1)
            .scaleEffect(enabled && configuration.isPressed && !reduceMotion ? 0.97 : 1)
            .animation(reduceMotion ? nil : .snappy(duration: 0.16), value: configuration.isPressed)
    }
}

struct WeavePrimaryButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var height: CGFloat = 34

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(Color.weaveOnPrimary)
            .padding(.horizontal, height / 2)
            .frame(height: height)
            .background(Color.weavePrimary, in: Capsule())
            .overlay { HoverVeil() }
            .opacity(!enabled ? 0.4 : configuration.isPressed ? 0.8 : 1)
            .scaleEffect(enabled && configuration.isPressed && !reduceMotion ? 0.97 : 1)
            .animation(reduceMotion ? nil : .snappy(duration: 0.16), value: configuration.isPressed)
    }

    /// A filled button lightens instead of darkening.
    private struct HoverVeil: View {
        @Environment(\.isEnabled) private var enabled
        @State private var hovering = false

        var body: some View {
            Capsule().fill(Color.weaveOnPrimary.opacity(hovering && enabled ? 0.1 : 0.0001))
                .onHover { hovering = $0 }
        }
    }
}

/// Every other button of a page or sheet.
struct WeaveSoftButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.onPainting) private var onPainting

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .medium))
            .lineLimit(1)
            .foregroundStyle(configuration.role == .destructive ? Color.weaveError : .weaveInk)
            .padding(.horizontal, 14)
            .frame(height: 30)
            .weaveHover(radius: 15, resting: onPainting ? .weavePaper : .weaveHover)
            .contentShape(Capsule())
            .opacity(!enabled ? 0.4 : configuration.isPressed ? 0.75 : 1)
            .scaleEffect(enabled && configuration.isPressed && !reduceMotion ? 0.97 : 1)
            .animation(reduceMotion ? nil : .snappy(duration: 0.16), value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == WeavePrimaryButtonStyle {
    static var weavePrimary: WeavePrimaryButtonStyle { WeavePrimaryButtonStyle() }
    /// The one action of an empty page or a sheet about one thing.
    static var weaveLarge: WeavePrimaryButtonStyle { WeavePrimaryButtonStyle(height: 40) }
}

extension ButtonStyle where Self == WeaveSoftButtonStyle {
    static var weaveSoft: WeaveSoftButtonStyle { WeaveSoftButtonStyle() }
}

/// One stroke as the state, one headline, one line and one button, like Android's update page.
struct WeaveMoment<Actions: View>: View {
    let stage: WeaveStage
    let title: String
    var detail: String?
    var height: CGFloat = 190
    @ViewBuilder var actions: () -> Actions

    var body: some View {
        VStack(spacing: 0) {
            WeaveStrands(stage: stage, home: false)
                .frame(maxWidth: 560)
                .frame(height: height)
            Text(title)
                .font(.custom("Songti SC", size: 28).weight(.bold))
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let detail {
                Text(detail)
                    .font(.system(size: 14))
                    .foregroundStyle(Color.weaveMuted)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 8)
            }
            HStack(spacing: 10) { actions() }.padding(.top, 22)
        }
        .foregroundStyle(Color.weaveInk)
        .frame(maxWidth: .infinity)
    }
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

/// The field of a sheet or card. The line around it says where typing goes.
struct WeaveFieldStyle: ViewModifier {
    var height: CGFloat = 36
    @FocusState private var focused: Bool

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        content
            .textFieldStyle(.plain)
            .focused($focused)
            .padding(.horizontal, 12)
            .frame(height: height)
            .background(Color.weaveHover, in: shape)
            .overlay(shape.strokeBorder(Color.weaveAccent.opacity(focused ? 0.55 : 0), lineWidth: 1.2))
            .animation(.easeOut(duration: 0.12), value: focused)
    }
}

struct SheetField: View {
    let prompt: String
    @Binding var text: String
    var monospaced = false

    var body: some View {
        TextField(prompt, text: $text)
            .font(.system(size: 13, design: monospaced ? .monospaced : .default))
            .modifier(WeaveFieldStyle())
    }
}

struct SheetNote: View {
    let text: String
    var failed = false
    var done = false

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            if failed { Image(systemName: "exclamationmark.triangle") }
            if done { Image(systemName: "checkmark") }
            Text(text).fixedSize(horizontal: false, vertical: true)
        }
        .font(.system(size: 12))
        .foregroundStyle(failed ? Color.weaveError : done ? .weaveGood : .weaveMuted)
    }
}

/// A label with its control at the other end.
struct SheetChoice<Trailing: View>: View {
    let title: String
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack {
            Text(L(title)).font(.system(size: 13)).foregroundStyle(Color.weaveInk)
            Spacer(minLength: 12)
            trailing()
        }
        .frame(minHeight: 30)
    }
}

/// Every sheet: the page title's face, one way out, and room for the one action at the bottom.
struct SheetFrame<Accessory: View, Content: View>: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    /// User data is shown as written; app copy is translated.
    var verbatim = false
    var width: CGFloat = 480
    /// Keeps the sheet open while something must finish.
    var busy = false
    @ViewBuilder var accessory: () -> Accessory
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                Text(verbatim ? title : L(title))
                    .font(.custom("Songti SC", size: 24).weight(.bold))
                    .foregroundStyle(Color.weaveInk)
                    .lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 12)
                accessory()
                WeaveIconButton(symbol: "xmark", label: "关闭") { dismiss() }
                    .keyboardShortcut(.cancelAction)
                    .disabled(busy)
            }
            .padding(.bottom, 2)
            content()
        }
        .padding(24)
        .frame(width: width)
        .background(Color.weavePaper)
        .buttonStyle(.weaveSoft)
        .toggleStyle(.switch)
        .tint(.weaveAccent)
    }
}

extension SheetFrame where Accessory == EmptyView {
    init(title: String, verbatim: Bool = false, width: CGFloat = 480, busy: Bool = false,
         @ViewBuilder content: @escaping () -> Content) {
        self.init(title: title, verbatim: verbatim, width: width, busy: busy, accessory: { EmptyView() }, content: content)
    }
}

/// A group heading with its own controls.
struct WeaveHeading<Trailing: View>: View {
    let title: String
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack {
            Text(L(title)).font(.system(size: 14, weight: .semibold)).foregroundStyle(Color.weaveInk)
            Spacer()
            trailing()
        }
        .padding(.leading, 4)
        .padding(.trailing, 12)
    }
}

/// A share of a whole, or a delay, as one thin thread.
struct WeaveBar: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.layoutDirection) private var direction
    let fraction: Double
    var color = Color.weaveAccent
    @State private var drawn = false

    var body: some View {
        Rectangle().fill(color)
            .scaleEffect(x: drawn || reduceMotion ? min(1, max(0.015, fraction)) : 0,
                         anchor: direction == .rightToLeft ? .trailing : .leading)
            .background(Color.weaveHover)
            .clipShape(Capsule())
            .frame(height: 3)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.45), value: fraction)
            .onAppear { withAnimation(reduceMotion ? nil : .easeOut(duration: 0.45)) { drawn = true } }
            .accessibilityHidden(true)
    }
}

/// A quiet symbol that opens choices.
struct WeaveIconMenu<Items: View>: View {
    let symbol: String
    let label: String
    @ViewBuilder var items: () -> Items

    var body: some View {
        Menu(content: items) {
            Image(systemName: symbol)
                .font(.system(size: 13, weight: .medium))
                .foregroundStyle(Color.weaveMuted)
                .frame(width: 30, height: 30)
                .weaveHover(radius: 9)
                .contentShape(Rectangle())
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .fixedSize()
        .help(L(label))
        .accessibilityLabel(L(label))
    }
}

/// A tick in place of the word for a moment, in the word's own width. `action` says whether it worked.
struct ConfirmingButton: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let title: String
    let action: @MainActor () -> Bool
    @State private var times = 0
    @State private var ticked = false

    var body: some View {
        Button { if action() { times += 1 } } label: {
            Text(L(title))
                .opacity(ticked ? 0 : 1)
                .overlay {
                    Image(systemName: "checkmark").font(.system(size: 12, weight: .semibold)).foregroundStyle(Color.weaveGood)
                        .opacity(ticked ? 1 : 0)
                        .scaleEffect(ticked || reduceMotion ? 1 : 0.6)
                }
                .animation(reduceMotion ? nil : .snappy(duration: 0.2), value: ticked)
        }
        .accessibilityLabel(L(title))
        .task(id: times) {
            guard times > 0 else { return }
            ticked = true
            try? await Task.sleep(for: .seconds(1.4))
            if !Task.isCancelled { ticked = false }
        }
    }
}

/// Says that the copy happened, where nothing else on screen changes.
struct CopyButton: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let title: String
    let copy: () -> Void
    @State private var copies = 0
    @State private var copied = false

    var body: some View {
        Button {
            copy()
            copies += 1
        } label: {
            HStack(spacing: 6) {
                Image(systemName: copied ? "checkmark" : "doc.on.doc")
                    .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                    .foregroundStyle(copied ? Color.weaveGood : .weaveMuted)
                Text(L(title))
            }
        }
        .task(id: copies) {
            guard copies > 0 else { return }
            copied = true
            try? await Task.sleep(for: .seconds(1.4))
            if !Task.isCancelled { copied = false }
        }
    }
}
