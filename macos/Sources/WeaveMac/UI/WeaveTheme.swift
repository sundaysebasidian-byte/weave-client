import AppKit
import SwiftUI

/// Android's minimal palette, light and dark (app/.../ui/theme/Theme.kt).
extension Color {
    static let weaveInk = weave("Ink", 0x17222C, 0xECEEF1)
    static let weavePrimary = weave("Primary", 0x21394B, 0xE4E8ED)
    static let weaveOnPrimary = weave("OnPrimary", 0xFFFFFF, 0x0C0D10)
    static let weavePrimaryContainer = weave("PrimaryContainer", 0xD9E5EE, 0x2C3037)
    static let weaveSecondaryContainer = weave("SecondaryContainer", 0xDCEAE4, 0x24272C)
    static let weaveSurfaceVariant = weave("SurfaceVariant", 0xE3E8ED, 0x24272C)
    static let weaveAcid = weavePrimaryContainer
    static let weaveTeal = weave("Teal", 0x4C6A61, 0x6FD3A8)
    static let weaveCanvas = weave("Canvas", 0xEDF0F3, 0x0C0D10)
    static let weavePaper = weave("Paper", 0xFFFFFF, 0x191B1F)
    static let weaveMuted = weave("Muted", 0x55636F, 0xA3A9B3)
    static let weaveStroke = weave("Stroke", 0xD1D8DE, 0x2B2D33)
    static let weaveGood = weave("Good", 0x137A55, 0x6FD3A8)
    static let weaveError = weave("Error", 0xBA1A1A, 0xFFB4AB)

    private static func weave(_ name: String, _ light: UInt32, _ dark: UInt32) -> Color {
        Color(nsColor: NSColor(name: "Weave" + name) { appearance in
            let value = appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? dark : light
            return NSColor(srgbRed: CGFloat(value >> 16 & 0xFF) / 255, green: CGFloat(value >> 8 & 0xFF) / 255,
                           blue: CGFloat(value & 0xFF) / 255, alpha: 1)
        })
    }
}

/// Dark mode stays flat: no shadows or hairline borders.
struct WeaveRaised: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    let radius: CGFloat

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        content
            .background(Color.weavePaper, in: shape)
            .overlay { if scheme == .light { shape.strokeBorder(Color.weaveStroke, lineWidth: 0.5) } }
            .shadow(color: scheme == .light ? Color.weavePrimary.opacity(0.10) : .clear, radius: 4, y: 2)
    }
}

extension View {
    func weaveRaised(radius: CGFloat) -> some View { modifier(WeaveRaised(radius: radius)) }
}
