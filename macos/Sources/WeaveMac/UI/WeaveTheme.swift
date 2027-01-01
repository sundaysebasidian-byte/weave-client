import AppKit
import SwiftUI

/// Android's appearances (app/.../ui/theme/Theme.kt).
enum WeavePalette: String, CaseIterable, Identifiable, Sendable {
    case system, light, whiteGreen, dark, paper, sunrise, waterLilies, poppy, twilight

    var id: String { rawValue }

    var title: String {
        switch self {
        case .system: "跟随系统外观"
        case .light: "浅色模式"
        case .whiteGreen: "白绿"
        case .dark: "深色模式"
        case .paper: "素纸"
        case .sunrise: "日出·印象"
        case .waterLilies: "睡莲"
        case .poppy: "罂粟田"
        case .twilight: "暮色花园"
        }
    }

    /// Nil follows the system setting.
    var appearance: NSAppearance.Name? {
        switch self {
        case .dark: .darkAqua
        case .light, .whiteGreen, .paper: .aqua
        default: nil
        }
    }

    /// The palette the shared colours are read from; the root view rebuilds when it changes.
    nonisolated(unsafe) static var current = WeavePalette.system

    func colors(dark: Bool) -> WeaveColors {
        switch self {
        case .system, .light, .dark:
            dark ? .minimalDark : .minimalLight
        case .whiteGreen:
            WeaveColors(ink: 0x151813, primary: 0x2C6E16, onPrimary: 0xFFFFFF, primaryContainer: 0xE6F0DF,
                        secondaryContainer: 0xEAF2E6, surfaceVariant: 0xF1F3F0, teal: 0x2C6E16, canvas: 0xFFFFFF,
                        paper: 0xF9FAF8, muted: 0x646960, stroke: 0xE0E5DC, good: 0x2C6E16, error: 0xC0282D)
        case .paper:
            WeaveColors(ink: 0x171717, primary: 0x171717, onPrimary: 0xFFFFFF, primaryContainer: 0xECECEC,
                        secondaryContainer: 0xF0F0F0, surfaceVariant: 0xF2F2F2, teal: 0x252525, canvas: 0xFFFFFF,
                        paper: 0xFAFAFA, muted: 0x606060, stroke: 0xE2E2E2, good: 0x353535, error: 0xC0282D)
        case .sunrise:
            dark ? .art(ink: 0xEAE9E2, accent: 0x8FBAB1, lavender: 0xB9ABD0, canvas: 0x172333, paper: 0x203047,
                        muted: 0xB5BDCB, good: 0x8CB9AE, dark: true)
                 : .art(ink: 0x3E5875, accent: 0xA0BAB1, lavender: 0xB8AAC5, canvas: 0xF2ECE2, paper: 0xFFF9F0,
                        muted: 0x747986, good: 0x527C74, dark: false)
        case .waterLilies:
            dark ? .art(ink: 0xEAF1ED, accent: 0x8AB7AF, lavender: 0xB6ABD0, canvas: 0x17282B, paper: 0x203B40,
                        muted: 0xB7C6C7, good: 0x83B8AE, dark: true)
                 : .art(ink: 0x405D6B, accent: 0x97BDB5, lavender: 0xAAA1C3, canvas: 0xEDF1EE, paper: 0xFAFCF8,
                        muted: 0x6D7A83, good: 0x4F7D75, dark: false)
        case .poppy:
            dark ? .art(ink: 0xF4EDE2, accent: 0xAFC39F, lavender: 0xC7B2C8, canvas: 0x28231F, paper: 0x3A302B,
                        muted: 0xC5B9AE, good: 0xA6BE9A, dark: true)
                 : .art(ink: 0x5A5260, accent: 0xAAB8A0, lavender: 0xB8A5BD, canvas: 0xF3ECE3, paper: 0xFFF9F0,
                        muted: 0x7D7475, good: 0x647B67, dark: false)
        case .twilight:
            dark ? .art(ink: 0xEFEAF2, accent: 0x9FB4CC, lavender: 0xC3AED0, canvas: 0x1C2031, paper: 0x292F49,
                        muted: 0xBEC1D1, good: 0x9FBAC4, dark: true)
                 : .art(ink: 0x3C456E, accent: 0x9CAFC0, lavender: 0xB59DBC, canvas: 0xF0EBF0, paper: 0xFCF8F1,
                        muted: 0x76758A, good: 0x5B7780, dark: false)
        }
    }
}

struct WeaveColors: Equatable {
    var ink, primary, onPrimary, primaryContainer, secondaryContainer, surfaceVariant: UInt32
    var teal, canvas, paper, muted, stroke, good, error: UInt32

    static let minimalLight = WeaveColors(
        ink: 0x17222C, primary: 0x21394B, onPrimary: 0xFFFFFF, primaryContainer: 0xD9E5EE,
        secondaryContainer: 0xDCEAE4, surfaceVariant: 0xE3E8ED, teal: 0x4C6A61, canvas: 0xEDF0F3,
        paper: 0xFFFFFF, muted: 0x55636F, stroke: 0xD1D8DE, good: 0x137A55, error: 0xBA1A1A)
    static let minimalDark = WeaveColors(
        ink: 0xECEEF1, primary: 0xE4E8ED, onPrimary: 0x0C0D10, primaryContainer: 0x2C3037,
        secondaryContainer: 0x24272C, surfaceVariant: 0x24272C, teal: 0x6FD3A8, canvas: 0x0C0D10,
        paper: 0x191B1F, muted: 0xA3A9B3, stroke: 0x2B2D33, good: 0x6FD3A8, error: 0xFFB4AB)

    private static func mix(_ first: UInt32, _ second: UInt32, _ weight: Double) -> UInt32 {
        var result: UInt32 = 0
        for shift in [16, 8, 0] as [UInt32] {
            let value = Double(first >> shift & 0xFF) * (1 - weight) + Double(second >> shift & 0xFF) * weight
            result |= UInt32(value.rounded()) << shift
        }
        return result
    }

    private var isDark: Bool { (canvas >> 16 & 0xFF) + (canvas >> 8 & 0xFF) + (canvas & 0xFF) < 3 * 0x80 }

    // Derived from Android's colours for the parts only the Mac has: the rail and the pointer.
    /// The rail sits one quiet step away from the page.
    var rail: UInt32 { isDark ? Self.mix(canvas, 0xFFFFFF, 0.06) : Self.mix(canvas, primary, 0.045) }
    /// Icons, switches and threads that carry a choice.
    var accent: UInt32 {
        switch self {
        case .minimalLight: 0x2E5871
        case .minimalDark: 0x9CC4DA
        default: primary
        }
    }
    /// Behind the chosen row.
    var selection: UInt32 {
        switch self {
        case .minimalLight: 0xC1D3DF
        case .minimalDark: 0x2F3E47
        default: primaryContainer
        }
    }
    /// A wash under the pointer and inside fields, over any surface.
    var hover: UInt32 { Self.mix(paper, ink, isDark ? 0.07 : 0.055) }

    static func art(ink: UInt32, accent: UInt32, lavender: UInt32, canvas: UInt32, paper: UInt32,
                    muted: UInt32, good: UInt32, dark: Bool) -> WeaveColors {
        return WeaveColors(
            ink: ink, primary: dark ? accent : ink, onPrimary: dark ? canvas : paper,
            primaryContainer: dark ? mix(accent, canvas, 0.6) : mix(accent, paper, 0.45),
            secondaryContainer: dark ? mix(lavender, canvas, 0.7) : mix(canvas, lavender, 0.42),
            surfaceVariant: dark ? mix(paper, accent, 0.24) : mix(canvas, accent, 0.24),
            teal: good, canvas: canvas, paper: paper, muted: muted,
            stroke: mix(paper, muted, dark ? 0.34 : 0.22), good: good, error: dark ? 0xFF8A80 : 0xB3261E)
    }
}

/// Immutable named catalog entries, one provider per palette/semantic role.
enum WeaveColorRole: String, CaseIterable, Sendable {
    case ink = "Ink"
    case primary = "Primary"
    case onPrimary = "OnPrimary"
    case primaryContainer = "PrimaryContainer"
    case secondaryContainer = "SecondaryContainer"
    case surfaceVariant = "SurfaceVariant"
    case teal = "Teal"
    case canvas = "Canvas"
    case paper = "Paper"
    case muted = "Muted"
    case stroke = "Stroke"
    case good = "Good"
    case error = "Error"
    case rail = "Rail"
    case accent = "Accent"
    case selection = "Selection"
    case hover = "Hover"

    var key: KeyPath<WeaveColors, UInt32> {
        switch self {
        case .ink: \.ink
        case .primary: \.primary
        case .onPrimary: \.onPrimary
        case .primaryContainer: \.primaryContainer
        case .secondaryContainer: \.secondaryContainer
        case .surfaceVariant: \.surfaceVariant
        case .teal: \.teal
        case .canvas: \.canvas
        case .paper: \.paper
        case .muted: \.muted
        case .stroke: \.stroke
        case .good: \.good
        case .error: \.error
        case .rail: \.rail
        case .accent: \.accent
        case .selection: \.selection
        case .hover: \.hover
        }
    }
}

enum WeaveDynamicColors {
    // NSColor is immutable and thread-safe. The complete bounded table is
    // initialized once on first presentation (not during a native menu-only start).
    private static let table: [WeavePalette: [WeaveColorRole: NSColor]] =
        Dictionary(uniqueKeysWithValues: WeavePalette.allCases.map { palette in
            let light = palette.colors(dark: false)
            let dark = palette.colors(dark: true)
            let roles = Dictionary(uniqueKeysWithValues: WeaveColorRole.allCases.map { role in
                let lightColor = rgb(light[keyPath: role.key])
                let darkColor = rgb(dark[keyPath: role.key])
                let color = NSColor(name: "Weave" + role.rawValue + palette.rawValue) { appearance in
                    appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? darkColor : lightColor
                }
                return (role, color)
            })
            return (palette, roles)
        })

    static func color(for palette: WeavePalette, role: WeaveColorRole) -> NSColor {
        table[palette]![role]!
    }

    private static func rgb(_ value: UInt32) -> NSColor {
        NSColor(srgbRed: CGFloat(value >> 16 & 0xFF) / 255, green: CGFloat(value >> 8 & 0xFF) / 255,
                blue: CGFloat(value & 0xFF) / 255, alpha: 1)
    }
}

extension Color {
    static var weaveInk: Color { weave(.ink) }
    static var weavePrimary: Color { weave(.primary) }
    static var weaveOnPrimary: Color { weave(.onPrimary) }
    static var weavePrimaryContainer: Color { weave(.primaryContainer) }
    static var weaveSecondaryContainer: Color { weave(.secondaryContainer) }
    static var weaveSurfaceVariant: Color { weave(.surfaceVariant) }
    static var weaveTeal: Color { weave(.teal) }
    static var weaveCanvas: Color { weave(.canvas) }
    static var weavePaper: Color { weave(.paper) }
    static var weaveMuted: Color { weave(.muted) }
    static var weaveStroke: Color { weave(.stroke) }
    static var weaveGood: Color { weave(.good) }
    static var weaveError: Color { weave(.error) }
    static var weaveRail: Color { weave(.rail) }
    static var weaveAccent: Color { weave(.accent) }
    static var weaveSelection: Color { weave(.selection) }
    static var weaveHover: Color { weave(.hover) }

    private static func weave(_ role: WeaveColorRole) -> Color {
        Color(nsColor: WeaveDynamicColors.color(for: WeavePalette.current, role: role))
    }
}

/// Every theme is flat. The two whose page is as white as the card get a hairline instead.
struct WeaveRaised: ViewModifier {
    let radius: CGFloat

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        let palette = WeavePalette.current
        content
            .background(Color.weavePaper, in: shape)
            .overlay { if palette == .paper || palette == .whiteGreen { shape.strokeBorder(Color.weaveStroke, lineWidth: 0.5) } }
    }
}

extension View {
    func weaveRaised(radius: CGFloat) -> some View { modifier(WeaveRaised(radius: radius)) }
}
