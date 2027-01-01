using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;
using WinColor = global::Windows.UI.Color;

namespace Weave.Windows;

/// <summary>
/// Theme and light/dark. The user picks one of the themes and, separately, follows Windows or pins light or dark. Applying a choice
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
        InitializePainting();
    }

    private void RefreshAppearanceLanguage()
    {
        RefreshOptions(ModeSelector, new[] { L.T("跟随系统"), L.T("浅色"), L.T("深色") });
        RefreshOptions(CloseBehaviorSelector, new[] { L.T("最小化到托盘"), L.T("退出程序") });
        foreach (var choice in _themeChoices) choice.RefreshLanguage();
        UpdateThemeToggle();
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
                SetThemeBrushes(false, theme.Light);
                SetThemeBrushes(true, theme.Dark);
                _appliedPalette = _appearance.Theme;
            }
            // Changing resources/RequestedTheme can synchronously rebuild
            // selectors. Keep their handlers suppressed for the complete switch.
            RootGrid.RequestedTheme = _appearanceDark ? ElementTheme.Dark : ElementTheme.Light;
            var colors = theme.For(_appearanceDark);
            ApplyCaptionColors(Rgb(colors.Ink), Rgb(colors.Muted));
            foreach (var choice in _themeChoices) choice.SetDark(_appearanceDark);
            ThemeGallery.SelectedIndex = _appearance.Theme;
            ModeSelector.SelectedIndex = (int)_appearance.Mode;
            ThemeToggleButton.IsChecked = _appearanceDark;
            UpdateThemeToggle();
            UpdateRailShape();
            UpdateShadows();
            UpdateStrandColors();
            _paintingShown = null;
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

    private static void SetThemeBrushes(bool dark, ThemeColors c)
    {
        var d = ThemeDictionary(dark);
        void Solid(string name, WinColor value) => ((SolidColorBrush)d["Weave" + name + "Brush"]).Color = value;
        const string White = "FFFFFF";
        var on = c.Surfaces(dark);
        foreach (var (name, hex) in new[]
        {
            ("Canvas", c.Base), ("Card", c.Card), ("Pop", c.Card), ("Ink", c.Ink), ("Muted", c.Muted), ("Faint", c.Faint),
            ("Accent", c.Accent), ("AccentHover", Appearance.Mix(c.Accent, White, 0.10)), ("AccentPressed", c.Accent2), ("OnAccent", c.OnAccent),
            ("Success", c.Success), ("Caution", c.Caution), ("Danger", c.Danger),
            ("Sunk", on.Sunk), ("Container", on.Container), ("Segment", on.Segment), ("Track", on.Track), ("Line", on.Line), ("Stroke", on.Stroke),
            ("SuccessFill", on.SuccessFill), ("CautionFill", on.CautionFill), ("DangerFill", on.DangerFill),
            ("Rail", on.Rail), ("Selection", on.Selection), ("RailAccent", on.RailAccent),
        }) Solid(name, Rgb(hex));
        // Cards are parted from the canvas by a hairline in light mode and by their own shade in dark mode.
        Solid("CardStroke", Rgb(dark ? on.Stroke : Appearance.Mix(c.Card, c.Ink, 0.07), dark ? 0 : 1));
        Solid("SubtleFill", Rgb(c.Ink, dark ? 0.08 : 0.06));
        Solid("SubtlePressed", Rgb(c.Ink, dark ? 0.14 : 0.11));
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

    private void UpdateStrandColors()
    {
        ApplyStrandColors();
        UpdateRouteStrands();
        UpdateEvidence();
    }

    // Names what a press leads to, as Android does: moon and "dark" in the light, sun and "light" in the dark.
    private void UpdateThemeToggle()
    {
        ThemeToggleGlyph.Glyph = _appearanceDark ? "\uE024" : "\uE023";
        ThemeToggleLabel.Text = L.T(_appearanceDark ? "浅色" : "深色");
    }

    // As on macOS: the rail is a flat tinted panel, except over a painting, which runs behind the whole window and
    // turns the rail into a sheet lying on it.
    private void UpdateRailShape()
    {
        var painted = Painting is not null;
        SidebarCard.Visibility = painted ? Visibility.Visible : Visibility.Collapsed;
        SidebarPanel.Visibility = painted ? Visibility.Collapsed : Visibility.Visible;
        SidebarSurface.Margin = painted ? new Thickness(8, 8, 0, 8) : new Thickness(0);
    }

    private void MoveNavPill(object selected)
    {
        // Rows have one height, so the place follows from the order alone, whatever the window size or language.
        if (NavPill is null || NavigationItems is null || selected is not FrameworkElement row) return;
        var index = NavigationItems.Children.IndexOf(row);
        if (index < 0) return;
        NavPill.TranslationTransition = _initialized && PageMotion.AnimationsAllowed
            ? new Vector3Transition { Duration = TimeSpan.FromMilliseconds(260) } : null;
        NavPill.Translation = new System.Numerics.Vector3(0, (float)(index * (row.Height + NavigationItems.Spacing)), 0);
    }

    private void UpdateShadows()
    {
        foreach (var card in new UIElement[] { SidebarCard, ExitCapsuleCard, DefaultExitCard, NodesPanel, ProxyRoutes, DirectRoutes, BlockedRoutes,
            AppearanceCard, EvidenceCard, ReceiveSection, SendSection })
        {
            card.Shadow = _appearanceDark ? null : new ThemeShadow();
            card.Translation = new System.Numerics.Vector3(0, 0, _appearanceDark ? 0 : 5);
        }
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
}
