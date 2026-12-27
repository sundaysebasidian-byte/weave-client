namespace Weave.Windows.Core;

// The dashboard owns presentation visibility. The desired connection state
// remains current even when no frames may be rendered.
internal sealed class KnotPresentation
{
    private bool _dashboardVisible = true;
    private bool _elementVisible = true;
    // A compact dashboard can remain loaded and selected while its Knot is
    // collapsed by the actual adaptive XAML visual state.
    internal bool Visible => _dashboardVisible && _elementVisible;
    internal KnotState Target { get; private set; } = KnotState.Idle;

    internal void Request(KnotState target) => Target = target;
    internal bool SetVisible(bool visible)
    {
        var before = Visible;
        _dashboardVisible = visible;
        return before != Visible;
    }

    internal bool SetElementVisible(bool visible)
    {
        var before = Visible;
        _elementVisible = visible;
        return before != Visible;
    }

    internal bool CanRender(bool unloaded, bool sealedForClose) => Visible && !unloaded && !sealedForClose;

    internal bool CanPublish(bool unloaded, bool sealedForClose, int frameGeneration, int currentGeneration) =>
        CanRender(unloaded, sealedForClose) && frameGeneration == currentGeneration;

    internal bool CanReusePaint(KnotState? paintedState, KnotPalette paintedPalette, KnotPalette currentPalette) =>
        paintedState == Target && paintedPalette == currentPalette;

    // Stable visual on return; a still-connecting knot can breathe from here
    // instead of replaying the entry animation or freezing at a stale frame.
    internal double SettledProgress => Target == KnotState.Connecting ? 0.7 : 1;

    internal static double ConnectingProgress(double start, TimeSpan elapsed)
    {
        var t = Math.Max(0, elapsed.TotalSeconds);
        return start + (0.85 - start) * (1 - Math.Exp(-t / 0.75)) + 0.015 * Math.Sin(t * 2.4);
    }
}
