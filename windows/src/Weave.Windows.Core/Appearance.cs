using System.Globalization;

namespace Weave.Windows.Core;

public enum AppearanceMode { System, Light, Dark }

/// <summary>
/// One palette, hex without '#'. A theme only names the canvas, the card, its text and its control colour; every other surface is
/// derived in <see cref="Surfaces"/>, so a new theme stays a handful of values.
/// </summary>
public sealed record ThemeColors(string Base, string Card, string Ink, string Muted, string Faint,
    string Accent, string Accent2, string OnAccent, string Success, string Caution, string Danger, ThemeSurfaces? Exact = null)
{
    public ThemeSurfaces Surfaces(bool dark) => Exact ?? (dark
        ? new(Sunk: Mix(Card, Ink, 0.05), Line: Mix(Card, Ink, 0.07), Stroke: Mix(Card, Ink, 0.09), Container: Mix(Card, Accent, 0.10),
            Track: Mix(Card, Ink, 0.10), Segment: Mix(Card, Ink, 0.15),
            SuccessFill: Mix(Card, Success, 0.15), CautionFill: Mix(Card, Caution, 0.15), DangerFill: Mix(Card, Danger, 0.15),
            Rail: Mix(Base, "FFFFFF", 0.06), Selection: Mix(Card, Accent, 0.10), RailAccent: Accent)
        : new(Sunk: Mix(Base, Ink, 0.03), Line: Mix(Card, Ink, 0.11), Stroke: Mix(Card, Ink, 0.19), Container: Mix(Card, Accent, 0.12),
            Track: Mix(Card, Ink, 0.15), Segment: Card,
            SuccessFill: Mix(Card, Success, 0.10), CautionFill: Mix(Card, Caution, 0.10), DangerFill: Mix(Card, Danger, 0.10),
            Rail: Mix(Base, Accent, 0.045), Selection: Mix(Card, Accent, 0.12), RailAccent: Accent));

    private static string Mix(string from, string to, double amount) => Appearance.Mix(from, to, amount);
}

/// <param name="Sunk">Fields and quiet chips, a step into the canvas.</param>
/// <param name="Line">Dividers between rows of one card.</param>
/// <param name="Stroke">The hairline around a raised card, drawn in light mode only.</param>
/// <param name="Container">The current item: the page in the rail, the chosen node, a chosen chip.</param>
/// <param name="Segment">The chosen part of a segmented control.</param>
/// <param name="Rail">The navigation panel, one quiet step away from the canvas, as on macOS.</param>
/// <param name="Selection">Behind the chosen page in the rail.</param>
/// <param name="RailAccent">The chosen page's icon.</param>
public sealed record ThemeSurfaces(string Sunk, string Line, string Stroke, string Container, string Track, string Segment,
    string SuccessFill, string CautionFill, string DangerFill,
    string Rail, string Selection, string RailAccent);

public sealed record AppearanceTheme(string Name, ThemeColors Light, ThemeColors Dark, MonetArt? Art = null)
{
    public ThemeColors For(bool dark) => dark ? Dark : Light;
}

/// <summary>
/// The painting behind a painted theme, with the values macOS uses (MonetArt.swift). Ink and glaze belong to the painting
/// only; cards and controls keep the palette's colours.
/// </summary>
/// <param name="Glaze">Opacity of the wash behind text on the painting, tuned per canvas so the text stays readable.</param>
/// <param name="HeaderTop">Where on the canvas a page header is cut from, as a fraction of its height.</param>
/// <param name="PreviewCentre">Where the theme picker's small picture is centred.</param>
public sealed record MonetArt(string File, string LightInk, string LightGlaze, string DarkGlaze, string Glint,
    double LightHome, double LightStrip, double DarkHome, double DarkStrip, double HeaderTop, double PreviewCentre)
{
    public const double CanvasWidth = 2048, CanvasHeight = 1280;
    /// <summary>How far the painting is dimmed at night.</summary>
    public const double NightShade = 0.5;

    public string Ink(bool dark) => dark ? "F4EDE2" : LightInk;
    public string Glaze(bool dark) => dark ? DarkGlaze : LightGlaze;
    public double Shade(bool dark, bool home) => dark ? (home ? DarkHome : DarkStrip) : (home ? LightHome : LightStrip);
}

/// <summary>The user's choice: which theme and whether it follows Windows, or is pinned to light or dark.</summary>
public readonly record struct AppearanceSetting(int Theme, AppearanceMode Mode)
{
    public static AppearanceSetting Default { get; } = new(0, AppearanceMode.System);

    public bool ResolveDark(bool systemIsDark) => Mode switch
    {
        AppearanceMode.Light => false,
        AppearanceMode.Dark => true,
        _ => systemIsDark,
    };

    public string Serialize() => $"v3:{Theme}:{Mode.ToString().ToLowerInvariant()}";

    /// <summary>
    /// Reads the saved text. v2 indices predate the minimal theme at index 0 and shift by one. The release before v2 stored a
    /// single palette index (0-7); it maps to the nearest theme and keeps its light/dark character so an existing install does
    /// not suddenly flip brightness.
    /// </summary>
    public static AppearanceSetting Parse(string? text)
    {
        text = text?.Trim();
        if (string.IsNullOrEmpty(text)) return Default;
        var v2 = text.StartsWith("v2:", StringComparison.Ordinal);
        if (v2 || text.StartsWith("v3:", StringComparison.Ordinal))
        {
            var parts = text.Split(':');
            if (parts.Length == 3 && int.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out var theme) &&
                Enum.TryParse<AppearanceMode>(parts[2], true, out var mode) && Enum.IsDefined(mode))
            {
                if (v2) theme++;
                if (theme < Appearance.Themes.Count) return new(theme, mode);
            }
            return Default;
        }
        if (int.TryParse(text, NumberStyles.None, CultureInfo.InvariantCulture, out var legacy) && legacy < Appearance.LegacyMap.Length)
            return Appearance.LegacyMap[legacy];
        return Default;
    }
}

public static class Appearance
{
    // Old palette index -> new setting: 浅色, 白绿, 深色, 素纸, 印象日出, 睡莲, 罂粟花田, 暮色花园.
    internal static readonly AppearanceSetting[] LegacyMap =
    {
        new(0, AppearanceMode.Light), new(2, AppearanceMode.Light), new(0, AppearanceMode.Dark), new(6, AppearanceMode.Light),
        new(1, AppearanceMode.Light), new(2, AppearanceMode.Light), new(3, AppearanceMode.Light), new(4, AppearanceMode.Light),
    };

    // One dominant hue per theme; colour beyond it is left to state. Muted text is tuned to >= 4.5:1.
    public static IReadOnlyList<AppearanceTheme> Themes { get; } = new[]
    {
        // The same values as Android's and macOS's minimal light and graphite dark (Theme.kt, WeaveTheme.swift).
        new AppearanceTheme("极简",
            new("EDF0F3", "FFFFFF", "17222C", "55636F", "A9B2BB", "21394B", "182B39", "FFFFFF", "137A55", "9A5B00", "C0282D",
                Exact: new("E3E8ED", "E2E7EB", "D1D8DE", "D9E5EE", "DCE2E8", "FFFFFF", "D8F0E5", "FCEBCB", "FBE0DE",
                    Rail: "E4E8EB", Selection: "C1D3DF", RailAccent: "2E5871")),
            new("0C0D10", "191B1F", "ECEEF1", "A3A9B3", "5C6168", "E4E8ED", "C9CFD6", "0C0D10", "6FD3A8", "F2BE62", "FF8A80",
                Exact: new("24272C", "282B31", "2B2D33", "2C3037", "2E3238", "383C44", "173328", "3A2C12", "3E1E1D",
                    Rail: "1B1C1E", Selection: "2F3E47", RailAccent: "9CC4DA"))),
        new AppearanceTheme("印象日出",
            new("F3EDE3", "FFFBF4", "27324F", "5E657F", "A3A7B8", "2F3A64", "232C50", "FFFFFF", "0F7B0F", "9D5D00", "C42B1C"),
            new("14161D", "23252E", "EFE8DE", "A2A5B4", "5B5F70", "E3A47E", "D38E66", "2A1710", "6CCB5F", "FCE100", "FF99A4"),
            new("sunrise.jpg", "FFF8EC", "172C45", "172C45", "F58A4E", 0.52, 0.38, 0, 0, 0.24, 0.46)),
        new AppearanceTheme("睡莲",
            new("EBF0EB", "FAFDFA", "213A38", "566E6B", "A0B2AE", "2B5A55", "1F4642", "FFFFFF", "0F7B0F", "9D5D00", "C42B1C"),
            new("0F1615", "1D2726", "E4EEE9", "93AAA4", "51635F", "8CC9B5", "6FB29D", "08201A", "6CCB5F", "FCE100", "FF99A4"),
            new("lilies.jpg", "FFFDF6", "143A40", "143A40", "F0A0B4", 0.51, 0.34, 0, 0, 0.20, 0.62)),
        new AppearanceTheme("罂粟花田",
            new("F2EDE2", "FFFCF4", "33372D", "666A58", "ABAE9E", "4A5A3D", "37452F", "FFFFFF", "0F7B0F", "9D5D00", "C42B1C"),
            new("15150F", "25251D", "EEEADD", "A3A28E", "5F5E50", "D8B36B", "C39D55", "231A06", "6CCB5F", "FCE100", "FF99A4"),
            new("poppy.jpg", "4A4256", "FFF9F0", "201A26", "DE4630", 0.05, 0.32, 0.16, 0.04, 0.27, 0.68)),
        new AppearanceTheme("暮色花园",
            new("EEEBEF", "FDFBFE", "2D2A48", "63617F", "ADACC0", "3E3A70", "2C2956", "FFFFFF", "0F7B0F", "9D5D00", "C42B1C"),
            new("121120", "211F33", "EBE8F5", "9F9EBC", "5A5974", "B6A7EE", "9E8FDC", "17123A", "6CCB5F", "FCE100", "FF99A4"),
            new("twilight.jpg", "FFF6E4", "22264E", "22264E", "F7B878", 0.43, 0.37, 0, 0, 0.30, 0.52)),
        new AppearanceTheme("星夜",
            new("ECEEF2", "FCFDFF", "1D2547", "5A6485", "A5ABC0", "242F63", "18214D", "FFFFFF", "0F7B0F", "9D5D00", "C42B1C"),
            new("0E1222", "1C2136", "EBEDF8", "98A2C8", "555E80", "E3C169", "CEA84F", "1E1704", "6CCB5F", "FCE100", "FF99A4")),
        new AppearanceTheme("素纸",
            new("F4F3F0", "FFFFFF", "1C1C20", "66666D", "B0B0B5", "232327", "121214", "FFFFFF", "0F7B0F", "9D5D00", "C42B1C"),
            new("111113", "212124", "F0EFEB", "9A9AA0", "56565C", "EDEBE3", "CDCAC1", "141416", "6CCB5F", "FCE100", "FF99A4")),
    };

    /// <summary>A step from one opaque colour toward another.</summary>
    public static string Mix(string from, string to, double amount)
    {
        var (r1, g1, b1, _) = ParseHex(from); var (r2, g2, b2, _) = ParseHex(to);
        static int Channel(byte a, byte b, double amount) => (int)Math.Round(a + (b - a) * amount);
        return $"{Channel(r1, r2, amount):X2}{Channel(g1, g2, amount):X2}{Channel(b1, b2, amount):X2}";
    }

    public static (byte R, byte G, byte B, byte A) ParseHex(string hex) => (
        Convert.ToByte(hex[..2], 16), Convert.ToByte(hex.Substring(2, 2), 16), Convert.ToByte(hex.Substring(4, 2), 16),
        hex.Length >= 8 ? Convert.ToByte(hex.Substring(6, 2), 16) : (byte)255);

    public static double Luminance(string hex)
    {
        var (r, g, b, _) = ParseHex(hex);
        static double Channel(byte value) { var s = value / 255.0; return s <= 0.03928 ? s / 12.92 : Math.Pow((s + 0.055) / 1.055, 2.4); }
        return 0.2126 * Channel(r) + 0.7152 * Channel(g) + 0.0722 * Channel(b);
    }

    /// <summary>WCAG contrast ratio between two opaque hex colours.</summary>
    public static double Contrast(string a, string b)
    {
        var x = Luminance(a); var y = Luminance(b);
        return (Math.Max(x, y) + 0.05) / (Math.Min(x, y) + 0.05);
    }
}
