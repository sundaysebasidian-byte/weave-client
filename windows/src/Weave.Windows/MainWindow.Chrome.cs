using Microsoft.UI.Xaml;
using WinRT.Interop;
using WinColor = global::Windows.UI.Color;

namespace Weave.Windows;

/// <summary>Window chrome: custom title bar over the solid canvas, icon, minimum size, caption button colours.</summary>
public sealed partial class MainWindow
{
    private WindowMinSize? _minSize;

    private void InitializeChrome()
    {
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        try
        {
            var icon = Path.Combine(AppContext.BaseDirectory, "Assets", "Weave.ico");
            if (File.Exists(icon)) AppWindow.SetIcon(icon);
        }
        catch (Exception) { /* The executable's own icon resource is still used. */ }
        _minSize = new WindowMinSize(WindowNative.GetWindowHandle(this), 480, 520);
    }

    // Caption buttons follow the palette, not the system theme: transparent at rest, ink-tinted on hover/press.
    private void ApplyCaptionColors(WinColor ink, WinColor muted)
    {
        try
        {
            if (!Microsoft.UI.Windowing.AppWindowTitleBar.IsCustomizationSupported()) return;
            var bar = AppWindow.TitleBar;
            var clear = Microsoft.UI.Colors.Transparent;
            bar.ButtonBackgroundColor = clear;
            bar.ButtonInactiveBackgroundColor = clear;
            bar.ButtonForegroundColor = ink;
            bar.ButtonInactiveForegroundColor = muted;
            bar.ButtonHoverForegroundColor = ink;
            bar.ButtonPressedForegroundColor = ink;
            bar.ButtonHoverBackgroundColor = WinColor.FromArgb(0x24, ink.R, ink.G, ink.B);
            bar.ButtonPressedBackgroundColor = WinColor.FromArgb(0x3D, ink.R, ink.G, ink.B);
        }
        catch (Exception) { /* Caption colours are cosmetic. */ }
    }
}
