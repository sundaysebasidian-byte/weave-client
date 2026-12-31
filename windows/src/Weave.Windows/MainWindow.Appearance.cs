using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;
using WinColor = global::Windows.UI.Color;

namespace Weave.Windows;

/// <summary>
/// Theme and light/dark. The user picks one of six themes and, separately, follows Windows or pins light or dark. Applying a choice
/// rewrites the shared brushes in App.xaml in place (both modes, so ThemeResource lookups are right either way), then flips
/// RequestedTheme; nothing is rebuilt and the proxy session is untouched.
/// </summary>
public sealed partial class MainWindow
{
    private AppearanceSetting _appearance = AppearanceSetting.Default;
    private bool _appearanceDark;
    private bool _applyingAppearance;
    private int _appliedPalette = -1;
    private AppearancePreferenceWriter? _appearanceWriter;
    private readonly List<ThemeChoice> _themeChoices = new();
    private global::Windows.UI.ViewManagement.UISettings? _uiSettings;
    private Microsoft.UI.Dispatching.DispatcherQueue? _appearanceDispatcher;
    private int _appearanceRefreshQueued;

    private void InitializeAppearanceControls()
    {
        ModeSelector.ItemsSource = new[] { L.T("跟随系统"), L.T("浅色"), L.T("深色") };
        CloseBehaviorSelector.ItemsSource = new[] { L.T("最小化到托盘"), L.T("退出程序") };
        for (var i = 0; i < Appearance.Themes.Count; i++) _themeChoices.Add(new ThemeChoice(i, Appearance.Themes[i], false));
        ThemeGallery.ItemsSource = _themeChoices;
    }

    private void RefreshAppearanceLanguage()
    {
        RefreshOptions(ModeSelector, new[] { L.T("跟随系统"), L.T("浅色"), L.T("深色") });
        RefreshOptions(CloseBehaviorSelector, new[] { L.T("最小化到托盘"), L.T("退出程序") });
        foreach (var choice in _themeChoices) choice.RefreshLanguage();
    }

    private void LoadAndApplyAppearance()
    {
        try { _appearance = AppearanceSetting.Parse(File.Exists(_themePath) ? File.ReadAllText(_themePath) : null); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        // Preview and capture overrides.
        if (int.TryParse(Environment.GetEnvironmentVariable("WEAVE_PREVIEW_THEME"), out var theme) && theme >= 0 && theme < Appearance.Themes.Count)
            _appearance = _appearance with { Theme = theme };
        if (Enum.TryParse<AppearanceMode>(Environment.GetEnvironmentVariable("WEAVE_PREVIEW_MODE"), true, out var mode))
            _appearance = _appearance with { Mode = mode };
        try
        {
            _uiSettings = new global::Windows.UI.ViewManagement.UISettings();
            // ColorValuesChanged is raised on a worker thread, often several
            // times for one system theme or accent change. Capture our dispatcher
            // on its owning UI thread, and read the latest value only there.
            Volatile.Write(ref _appearanceDispatcher, DispatcherQueue);
            _uiSettings.ColorValuesChanged += SystemColorValuesChanged;
        }
        catch (Exception) { RetireAppearance(); }
        ApplyAppearance(false);
    }

    private void SystemColorValuesChanged(global::Windows.UI.ViewManagement.UISettings sender, object args)
    {
        var queue = Volatile.Read(ref _appearanceDispatcher);
        if (queue is null || Interlocked.Exchange(ref _appearanceRefreshQueued, 1) != 0) return;
        try
        {
            if (queue.TryEnqueue(() =>
            {
                Interlocked.Exchange(ref _appearanceRefreshQueued, 0);
                if (_closed || _shuttingDown || !ReferenceEquals(Volatile.Read(ref _appearanceDispatcher), queue) ||
                    _appearance.Mode != AppearanceMode.System || !TryReadSystemDark(out var dark) || dark == _appearanceDark) return;
                // The app palettes do not depend on the Windows accent.
                // Only a real changed effective light/dark value repaints them.
                ApplyAppearance(false, dark);
            })) return;
        }
        catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
        { System.Diagnostics.Debug.WriteLine("Appearance dispatcher unavailable: " + error.GetType().Name); }
        Interlocked.Exchange(ref _appearanceRefreshQueued, 0);
    }

    private void RetireAppearance()
    {
        Volatile.Write(ref _appearanceDispatcher, null);
        var settings = _uiSettings;
        _uiSettings = null;
        if (settings is not null)
            try { settings.ColorValuesChanged -= SystemColorValuesChanged; }
            catch (Exception error) { System.Diagnostics.Debug.WriteLine("Appearance subscription cleanup unavailable: " + error.GetType().Name); }
    }

    private bool TryReadSystemDark(out bool dark)
    {
        dark = false;
        try
        {
            if (_uiSettings is null) return false;
            var c = _uiSettings.GetColorValue(global::Windows.UI.ViewManagement.UIColorType.Background);
            dark = c.R + c.G + c.B < 384;
            return true;
        }
        catch (Exception) { return false; }
    }

    private bool SystemIsDark() => TryReadSystemDark(out var dark) && dark;

    private void ApplyAppearance(bool save, bool? knownSystemDark = null)
    {
        _applyingAppearance = true;
        try
        {
            var theme = Appearance.Themes[_appearance.Theme];
            _appearanceDark = _appearance.ResolveDark(knownSystemDark ?? SystemIsDark());
            // Both dictionaries already contain the selected palette. A light/dark
            // toggle only changes the active dictionary, not every resource brush.
            if (_appliedPalette != _appearance.Theme)
            {
                SetThemeBrushes(false, theme.Light, theme.ExactGround);
                SetThemeBrushes(true, theme.Dark, theme.ExactGround);
                _appliedPalette = _appearance.Theme;
            }
            // Changing resources/RequestedTheme can synchronously rebuild
            // selectors. Keep their handlers suppressed for the complete switch.
            RootGrid.RequestedTheme = _appearanceDark ? ElementTheme.Dark : ElementTheme.Light;
            var colors = theme.For(_appearanceDark);
            ApplyCaptionColors(Rgb(colors.Ink), Rgb(colors.Muted));
            // With Mica the base is translucent so the wallpaper tints the window; captures and non-Mica systems get an opaque base.
            BackdropFallback.Opacity = _micaActive && !CaptureRequested ? (_appearanceDark ? 0.86 : 0.80) : 1;

            foreach (var choice in _themeChoices) choice.SetDark(_appearanceDark);
            ThemeGallery.SelectedIndex = _appearance.Theme;
            ModeSelector.SelectedIndex = (int)_appearance.Mode;
            ThemeToggleButton.IsChecked = _appearanceDark;
            ThemeToggleGlyph.Glyph = _appearanceDark ? "" : ""; // sun: go light / moon: go dark
            UpdateKnotPalette();
            UpdateNavigation();
            UpdateDashboard();
        }
        finally { _applyingAppearance = false; }
        if (!save) return;
        if (_closed || _shuttingDown) return;
        var queue = DispatcherQueue;
        _appearanceWriter ??= new(
            setting => AtomicFile.WriteAllBytes(_themePath, System.Text.Encoding.UTF8.GetBytes(setting.Serialize())),
            revision =>
            {
                try
                {
                    queue.TryEnqueue(() =>
                    {
                        if (!_closed && !_shuttingDown && _appearanceWriter?.IsLatest(revision) == true)
                            Toast(L.T("外观已切换，但偏好未能保存。"), MessageKind.Warning);
                    });
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                { System.Diagnostics.Debug.WriteLine("Appearance save feedback unavailable: " + error.GetType().Name); }
            });
        _appearanceWriter.Request(_appearance);
    }

    private static WinColor Rgb(string hex, double opacity = 1)
    {
        var (r, g, b, a) = Appearance.ParseHex(hex);
        return WinColor.FromArgb((byte)Math.Round(a * opacity), r, g, b);
    }

    private static string Hex(WinColor colour) => $"{colour.R:X2}{colour.G:X2}{colour.B:X2}";
    private static WinColor WithAlpha(WinColor colour, double opacity) { colour.A = (byte)Math.Round(255 * opacity); return colour; }

    private static WinColor Blend(string from, string to, double amount)
    {
        var (r1, g1, b1, _) = Appearance.ParseHex(from); var (r2, g2, b2, _) = Appearance.ParseHex(to);
        return WinColor.FromArgb(255, (byte)(r1 + (r2 - r1) * amount), (byte)(g1 + (g2 - g1) * amount), (byte)(b1 + (b2 - b1) * amount));
    }

    // Cool greys the theme bases are drawn toward (Android minimal light canvas F4F6F8, minimal dark 0B0E13).
    private const string ColdLight = "F0F3F7", ColdDark = "0D1015";

    private static void SetThemeBrushes(bool dark, ThemeColors c, bool exactGround)
    {
        var d = ThemeDictionary(dark);
        void Solid(string key, WinColor value) => ((SolidColorBrush)d[key]).Color = value;
        void Gradient(string key, params WinColor[] stops)
        {
            IList<GradientStop> collection = d[key] switch
            {
                LinearGradientBrush linear => linear.GradientStops,
                RadialGradientBrush radial => radial.GradientStops,
                _ => throw new InvalidOperationException(key + " is not a gradient brush"),
            };
            for (var i = 0; i < stops.Length; i++) collection[i].Color = stops[i];
        }
        const string White = "FFFFFF", Black = "000000";
        // Cold neutral ground, as on Android's minimal palettes: every theme keeps a trace of its own base, but the canvas and
        // the surfaces built on it read as cool grey. Ink, accent, ribbon and sun still carry the theme.
        // The minimal theme keeps its canvas exactly, so its graphite steps match Android's (canvas 0C0D10, card 17181C,
        // floating 1B1C20, raised 25272C) and its light canvas stays F4F6F8.
        var ground = exactGround ? c.Base : Hex(Blend(c.Base, dark ? ColdDark : ColdLight, dark ? 0.75 : 0.80));
        Solid("WeaveCanvasBrush", Rgb(ground));
        Solid("WeaveCardBrush", Blend(ground, White, dark ? (exactGround ? 0.045 : 0.06) : 0.55));
        Solid("WeavePopBrush", Blend(ground, White, dark ? (exactGround ? 0.06 : 0.09) : 0.70));
        // The current page's pill in the rail: a step of ink on the ground, opaque so Mica cannot wash it out.
        Solid("WeaveActiveFillBrush", Blend(ground, c.Ink, dark ? (exactGround ? 0.11 : 0.12) : 0.10));
        Solid("WeaveInkBrush", Rgb(c.Ink));
        Solid("WeaveMutedBrush", Rgb(c.Muted));
        Solid("WeaveFaintBrush", Rgb(c.Faint));
        Solid("WeaveAccentBrush", Rgb(c.Accent));
        Solid("WeaveAccent2Brush", Rgb(c.Accent2));
        Solid("WeaveSunBrush", Rgb(c.Sun));
        Solid("WeaveRimBrush", Rgb(c.Ink, 0.10));
        Solid("WeaveHairBrush", Rgb(c.Ink, 0.10));
        Solid("WeaveSubtleFillBrush", Rgb(c.Ink, dark ? 0.08 : 0.06));
        Solid("WeaveSubtlePressedBrush", Rgb(c.Ink, dark ? 0.14 : 0.11));
        Solid("WeaveSelectedBrush", dark ? Rgb(White, 0.10) : Rgb(White, 0.85));
        // Dark tiles carry only a breath of the ribbon colour over the cold ground, so they read as depth, not tinted slabs.
        Solid("WeaveTileBrush", dark ? WithAlpha(Blend(Hex(Blend(ground, c.Knot[0], 0.05)), White, 0.07), 0.78) : Rgb(White, 0.56));
        Solid("WeaveTileStrokeBrush", dark ? Rgb(White, 0.11) : Rgb(White, 0.80));
        Solid("WeaveTileOuterBrush", dark ? Rgb(White, 0) : Rgb(c.Ink, 0.07));
        Solid("WeaveSuccessBrush", Rgb(c.Success));
        Solid("WeaveCautionBrush", Rgb(c.Caution));
        Solid("WeaveDangerBrush", Rgb(c.Danger));
        Solid("WeaveActionTextBrush", Rgb(c.OnAccent));
        Solid("WeaveAccentFillBrush", Rgb(c.Accent));
        Solid("WeaveAccentFillHoverBrush", Blend(c.Accent, White, 0.10));
        Solid("WeaveAccentFillPressedBrush", Rgb(c.Accent2));
        Gradient("WeaveActionBrush", Rgb(c.Accent), Rgb(c.Accent2));
        Gradient("WeaveActionHoverBrush", Blend(c.Accent, White, 0.10), Blend(c.Accent2, White, 0.10));
        Gradient("WeaveActionPressedBrush", Rgb(c.Accent2), Blend(c.Accent2, Black, 0.14));
        for (var i = 0; i < 3; i++)
        {
            // Washes are a faint breath of the theme at the window's corners, quieter than the palette values so the ground stays neutral.
            var start = Rgb(c.Wash[i]); start.A = (byte)Math.Min(255, Math.Round(start.A * (dark ? 0.80 : 0.55))); var clear = start; clear.A = 0;
            Gradient("WeaveWash" + i + "Brush", start, clear);
        }
        // The area under the traffic line is a shade of ink: the middle ribbon colour is teal in several themes.
        var area = Blend(c.Ink, c.Knot[0], 0.35); area.A = dark ? (byte)0x40 : (byte)0x30; var none = area; none.A = 0;
        Gradient("WeaveChartAreaBrush", area, none);
        Gradient("WeaveChartLineBrush", Rgb(c.Knot[0]), Rgb(c.Knot[2]));
        Solid("WeaveChartDotBrush", Rgb(c.Knot[2]));
        // The hero's pool takes the theme's sun, blended toward the outer ribbon so it never reads as a flat orange disc.
        var glowCore = Blend(c.Sun, c.Knot[2], 0.35);
        WinColor Alpha(WinColor colour, byte a) { colour.A = a; return colour; }
        Gradient("WeaveHeroGlowBrush", Alpha(glowCore, dark ? (byte)0x8C : (byte)0x7A), Alpha(glowCore, dark ? (byte)0x2E : (byte)0x26), Alpha(glowCore, 0));
    }

    // The tokens live in a dictionary merged after XamlControlsResources so they outrank the stock control resources.
    private static ResourceDictionary ThemeDictionary(bool dark)
    {
        var name = dark ? "Dark" : "Light";
        foreach (var merged in Application.Current.Resources.MergedDictionaries)
            if (merged.ThemeDictionaries.TryGetValue(name, out var found) && found is ResourceDictionary rd && rd.ContainsKey("WeaveCanvasBrush")) return rd;
        return (ResourceDictionary)Application.Current.Resources.ThemeDictionaries[name];
    }

    private Brush ThemeBrush(string key) => (Brush)ThemeDictionary(_appearanceDark)[key];

    private ThemeColors CurrentColors => Appearance.Themes[_appearance.Theme].For(_appearanceDark);

    private void UpdateKnotPalette()
    {
        var c = CurrentColors;
        _knotPalette = new KnotPalette(c.Knot[0], c.Knot[1], c.Knot[2], c.Ink, c.Sun, c.Muted, _appearanceDark);
        _dashState = -1; _orbState = -1; // force the knot to be redrawn in the new colours
    }

    private void ModeSelector_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _closed || _shuttingDown || _applyingAppearance || ModeSelector.SelectedIndex < 0 || ModeSelector.SelectedIndex == (int)_appearance.Mode) return;
        _appearance = _appearance with { Mode = (AppearanceMode)ModeSelector.SelectedIndex };
        ApplyAppearance(true);
    }

    private void ThemeGallery_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || _closed || _shuttingDown || _applyingAppearance || ThemeGallery.SelectedIndex < 0 || ThemeGallery.SelectedIndex == _appearance.Theme) return;
        _appearance = _appearance with { Theme = ThemeGallery.SelectedIndex };
        ApplyAppearance(true);
    }

    private void ThemeToggle_StateChanged(object sender, RoutedEventArgs e)
    {
        if (!_initialized || _closed || _shuttingDown || _applyingAppearance ||
            sender is not ToggleButton { IsChecked: bool dark }) return;
        // Native toggle input carries the requested state (mouse, keyboard
        // and accessibility Toggle). Do not invert a stale painted value.
        var mode = dark ? AppearanceMode.Dark : AppearanceMode.Light;
        if (_appearance.Mode == mode && _appearanceDark == dark) return;
        _appearance = _appearance with { Mode = mode };
        ApplyAppearance(true);
    }

    private void CloseBehavior_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (!_initialized || CloseBehaviorSelector.SelectedIndex < 0) return;
        var requested = CloseBehaviorSelector.SelectedIndex == 0;
        if (requested == _closeToTray) return;
        try
        {
            AtomicFile.WriteAllBytes(Path.Combine(AppPaths.DataRoot, "close-behavior.txt"),
                requested ? "tray"u8 : "exit"u8);
            _closeToTray = requested;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            // The last durable choice stays active. Returning the selector to
            // that choice is a no-op for the synchronous reentrant event.
            CloseBehaviorSelector.SelectedIndex = _closeToTray ? 0 : 1;
            Toast(L.T("无法保存关闭窗口后的行为。"), MessageKind.Warning);
        }
    }

    private bool _closeToTray = true;

    private void LoadCloseBehavior()
    {
        try { _closeToTray = !File.Exists(Path.Combine(AppPaths.DataRoot, "close-behavior.txt")) || File.ReadAllText(Path.Combine(AppPaths.DataRoot, "close-behavior.txt")).Trim() != "exit"; }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        CloseBehaviorSelector.SelectedIndex = _closeToTray ? 0 : 1;
    }

    // Keeps the status pill clear of the system caption buttons, whatever their width at this DPI.
    private void UpdateTitleBarInset()
    {
        try
        {
            var scale = RootGrid.XamlRoot?.RasterizationScale ?? 1.0;
            var inset = AppWindow.TitleBar.RightInset / scale;
            TitleBarContent.Margin = new Thickness(0, 0, Math.Max(0, inset) + 12, 0);
        }
        catch (Exception) { /* The fixed margin from XAML is a fine fallback. */ }
    }
}
