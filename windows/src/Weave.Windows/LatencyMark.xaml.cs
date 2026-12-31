using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class LatencyMark : UserControl
{
    public static readonly DependencyProperty TestedProperty = DependencyProperty.Register(
        nameof(Tested), typeof(bool), typeof(LatencyMark), new PropertyMetadata(false, (d, _) => ((LatencyMark)d).Update()));
    public static readonly DependencyProperty MillisecondsProperty = DependencyProperty.Register(
        nameof(Milliseconds), typeof(int), typeof(LatencyMark), new PropertyMetadata(0, (d, _) => ((LatencyMark)d).Update()));

    public LatencyMark()
    {
        InitializeComponent();
        Loaded += (_, _) => Update();
    }

    public bool Tested { get => (bool)GetValue(TestedProperty); set => SetValue(TestedProperty, value); }
    /// <summary>The last delay; 0 when the test got no answer.</summary>
    public int Milliseconds { get => (int)GetValue(MillisecondsProperty); set => SetValue(MillisecondsProperty, value); }

    private void Update()
    {
        Root.Visibility = Tested ? Visibility.Visible : Visibility.Collapsed;
        if (!Tested) return;
        var lost = Milliseconds <= 0;
        Number.Text = lost ? L.T("超时") : Milliseconds + " ms";
        Mark.X2 = lost ? 38.8 : Math.Min(56, 12 + Milliseconds / 6.0) - 1.2;
        Mark.StrokeDashArray = lost ? new DoubleCollection { 0.5, 2.6 } : null;
        VisualStateManager.GoToState(this, LatencyScale.Tone(true, lost ? null : Milliseconds) switch
        {
            LatencyTone.Good => "Good", LatencyTone.Fair => "Fair", _ => "Slow",
        }, false);
    }
}
