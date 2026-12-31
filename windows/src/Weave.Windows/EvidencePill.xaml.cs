using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>What one check amounts to, as a word on the colour of its meaning.</summary>
public sealed partial class EvidencePill : UserControl
{
    public static readonly DependencyProperty ToneProperty = DependencyProperty.Register(
        nameof(Tone), typeof(ProbeEvidence), typeof(EvidencePill), new PropertyMetadata(ProbeEvidence.Pending, (d, _) => ((EvidencePill)d).Update()));
    public static readonly DependencyProperty TextProperty = DependencyProperty.Register(
        nameof(Text), typeof(string), typeof(EvidencePill), new PropertyMetadata("", (d, e) => ((EvidencePill)d).Label.Text = (string)e.NewValue));

    public EvidencePill()
    {
        InitializeComponent();
        Loaded += (_, _) => Update();
    }

    public ProbeEvidence Tone { get => (ProbeEvidence)GetValue(ToneProperty); set => SetValue(ToneProperty, value); }
    public string Text { get => (string)GetValue(TextProperty); set => SetValue(TextProperty, value); }

    private void Update() => VisualStateManager.GoToState(this, Tone.ToString(), false);
}
