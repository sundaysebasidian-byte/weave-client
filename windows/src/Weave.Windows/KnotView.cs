using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>
/// Shows the Weave knot. The pixels come from <see cref="KnotRenderer"/> at the display's real resolution.
/// State changes never jump: connecting weaves the ribbon in over the ghost, a confirmed connection finishes the weave and
/// lights the sun with a bloom and a ripple, and disconnecting cross-fades back to the ghost. Fades and the bloom are
/// independent (compositor) animations; only the weave itself redraws frames, on a worker at the display resolution.
/// </summary>
public sealed class KnotView : UserControl
{
    private const int LogicalSize = 360;
    // Where KnotRenderer puts the sun, as fractions of the square.
    private const double SunX = 0.80, SunY = 0.19, SunRadius = 0.055;
    private readonly Grid _root = new();
    private readonly Image _back = new() { Stretch = Stretch.Uniform, IsHitTestVisible = false };
    private readonly Image _front = new() { Stretch = Stretch.Uniform, IsHitTestVisible = false };
    private readonly Ellipse _bloom = new() { IsHitTestVisible = false, Opacity = 0, RenderTransformOrigin = new(0.5, 0.5) };
    private readonly Ellipse _ripple = new() { IsHitTestVisible = false, Opacity = 0, StrokeThickness = 1.4, RenderTransformOrigin = new(0.5, 0.5) };
    private readonly ScaleTransform _frontScale = new() { ScaleX = 1, ScaleY = 1 };
    private readonly ScaleTransform _bloomScale = new();
    private readonly ScaleTransform _rippleScale = new();
    private WriteableBitmap? _frontBitmap;
    private KnotPalette _palette;
    private readonly KnotPresentation _presentation = new();
    private KnotState? _paintedState;
    private KnotPalette _paintedPalette;
    private bool CanRender => _presentation.CanRender(_unloaded, _sealedForClose);
    private KnotState _state = KnotState.Idle;
    private double _progress = 1;
    private DispatcherQueueTimer? _timer;
    private Storyboard? _fade;
    private Storyboard? _ignite;
    private sealed record Frame(int Pixels, KnotPalette Palette, KnotState State, double Progress, int Generation);
    private Frame? _pendingFrame;
    private Task? _renderTask;
    private int _renderGeneration;
    private bool _unloaded = true;
    private bool _sealedForClose;
    private IDisposable? _motionObservation;
    private XamlRoot? _observedRoot;
    private double _rasterScale;

    public KnotView()
    {
        _front.RenderTransform = _frontScale;
        _front.RenderTransformOrigin = new(0.46, 0.52);
        _bloom.RenderTransform = _bloomScale;
        _ripple.RenderTransform = _rippleScale;
        _root.Children.Add(_back);
        _root.Children.Add(_front);
        _root.Children.Add(_bloom);
        _root.Children.Add(_ripple);
        Content = _root;
        IsTabStop = false;
        IsHitTestVisible = false;
        AutomationProperties.SetAccessibilityView(this, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
        // A live compact layout changes this actual element's Visibility
        // independently of page/tray/minimize state. Static self-callback:
        // no external observation, timer, or captured owner.
        RegisterPropertyChangedCallback(UIElement.VisibilityProperty, static (owner, _) =>
            ((KnotView)owner).ReconcileElementVisibility());
        Loaded += (_, _) =>
        {
            if (_sealedForClose) return;
            // Reconcile the actual element before enabling the loaded path.
            ReconcileElementVisibility();
            _unloaded = false;
            _motionObservation?.Dispose();
            _motionObservation = PageMotion.Observe(this, static (owner, _) =>
                ((KnotView)owner).ReconcileMotionPreference());
            _observedRoot = XamlRoot;
            if (_observedRoot is not null) _observedRoot.Changed += RasterScaleChanged;
            _rasterScale = XamlRoot?.RasterizationScale ?? 1;
            if (_palette != default && CanRender) RestorePresentation();
        };
        Unloaded += (_, _) => SuspendRendering();
        SizeChanged += (_, _) => { PlaceSun(); Render(); };
    }

    // Permanent close is fenced before asynchronous window teardown. Unloaded alone
    // can arrive after the compositor has started closing the bitmap's apartment.
    internal void StopRenderingForShutdown()
    {
        if (_sealedForClose) return;
        _sealedForClose = true;
        SuspendRendering();
    }

    private void SuspendRendering()
    {
        _motionObservation?.Dispose();
        _motionObservation = null;
        if (_unloaded) return;
        _unloaded = true;
        ++_renderGeneration;
        _pendingFrame = null;
        StopPresentationMotion();
        SettleTarget();
        if (_observedRoot is not null) _observedRoot.Changed -= RasterScaleChanged;
        _observedRoot = null;
        _frontBitmap = null;
    }

    // Called from the same dashboard visibility lifecycle as its traffic UI.
    // Do not queue hidden raster frames; a single already-running worker is
    // bounded by the existing renderer and fenced before it can publish.
    internal void SetPresentationVisible(bool visible)
    {
        if (_sealedForClose || !_presentation.SetVisible(visible)) return;
        ReconcileEffectiveVisibility();
    }

    private void ReconcileElementVisibility()
    {
        if (_sealedForClose || !_presentation.SetElementVisible(Visibility == Microsoft.UI.Xaml.Visibility.Visible)) return;
        ReconcileEffectiveVisibility();
    }

    private void ReconcileMotionPreference()
    {
        if (_unloaded || _sealedForClose) return;
        // Reuse the existing visibility generation/target settlement; it
        // fences old raster work, stops ongoing weaving/fades and resumes
        // only a still-current visible connecting target when motion returns.
        ReconcileEffectiveVisibility();
    }

    private void ReconcileEffectiveVisibility()
    {
        ++_renderGeneration;
        _pendingFrame = null;
        StopPresentationMotion();
        SettleTarget();
        if (CanRender) RestorePresentation();
        else if (!_unloaded) ResetCompositing();
    }

    private void SettleTarget()
    {
        _state = _presentation.Target;
        _progress = _presentation.SettledProgress;
    }

    private void StopPresentationMotion()
    {
        StopWeaving();
        var fade = _fade;
        _fade = null;
        fade?.Stop();
        var ignite = _ignite;
        _ignite = null;
        ignite?.Stop();
    }

    // Only called from a live loaded presentation, never from Unloaded/close.
    private void ResetCompositing()
    {
        _back.Source = null;
        _back.Opacity = 1;
        _front.Opacity = 1;
        _frontScale.ScaleX = _frontScale.ScaleY = 1;
        _bloom.Opacity = _ripple.Opacity = 0;
    }

    private void RestorePresentation()
    {
        if (!CanRender || _palette == default) return;
        ResetCompositing();
        SettleTarget();
        // Do not briefly display a previously connecting/connected or old-theme
        // bitmap after a hidden state change. A matching real last frame can be
        // retained until the fresh raster, preserving smooth visible return.
        if (!_presentation.CanReusePaint(_paintedState, _paintedPalette, _palette))
        {
            _front.Source = null;
            _frontBitmap = null;
            _paintedState = null;
        }
        Render();
        if (_state == KnotState.Connecting && PageMotion.AnimationsAllowed)
            RunWeaveTimer(_progress);
    }

    /// <summary>Draws the knot in a fixed state immediately (first frame, theme change).</summary>
    public void Apply(KnotPalette palette, KnotState state, double progress = 1)
    {
        if (_sealedForClose) return;
        _presentation.Request(state);
        _palette = palette;
        if (!CanRender) { SettleTarget(); return; }
        if (!PageMotion.AnimationsAllowed)
        {
            StopPresentationMotion();
            ResetCompositing();
        }
        else
        {
            StopWeaving();
            _fade?.Stop();
        }
        _renderGeneration++;
        _state = state; _progress = progress;
        _back.Source = null;
        _front.Opacity = 1;
        _frontScale.ScaleX = _frontScale.ScaleY = 1;
        Render();
    }

    /// <summary>Connecting: the ribbon weaves itself in and holds a little back until the link is confirmed.</summary>
    public void BeginWeaving(KnotPalette palette)
    {
        if (_sealedForClose) return;
        _presentation.Request(KnotState.Connecting);
        _palette = palette;
        if (!CanRender) { SettleTarget(); return; }
        if (!PageMotion.AnimationsAllowed) { Apply(palette, KnotState.Connecting, 0.7); return; }
        Snapshot();
        _state = KnotState.Connecting;
        _progress = 0;
        _front.Opacity = 1; // the ghost stays underneath while the ribbon is woven over it
        Render();
        RunWeaveTimer(0);
    }

    private void RunWeaveTimer(double start)
    {
        RunTimer(elapsed =>
        {
            // Same visible entry curve (start=0); resume from a settled
            // connecting ribbon instead of replaying or freezing that entry.
            _progress = KnotPresentation.ConnectingProgress(start, elapsed);
            Render();
            return false;
        });
    }

    /// <summary>Connected: finishes the weave from wherever it is, then lights the sun.</summary>
    public void CompleteWeave(KnotPalette palette)
    {
        if (_sealedForClose) return;
        _presentation.Request(KnotState.Connected);
        _palette = palette;
        if (!CanRender) { SettleTarget(); return; }
        if (!PageMotion.AnimationsAllowed) { Apply(palette, KnotState.Connected); return; }
        var start = _state == KnotState.Connecting ? Math.Clamp(_progress, 0, 1) : 0;
        if (_state != KnotState.Connecting)
        {
            Snapshot();
            _state = KnotState.Connecting; _progress = 0;
            _front.Opacity = 1;
            Render();
        }
        var duration = TimeSpan.FromMilliseconds(start > 0.1 ? 620 : 1100);
        RunTimer(elapsed =>
        {
            var x = Math.Clamp(elapsed / duration, 0, 1);
            _progress = start + (1 - start) * (1 - Math.Pow(1 - x, 3));
            if (x < 1) { Render(); return false; }
            _state = KnotState.Connected; _progress = 1;
            Snapshot();
            Render();
            _ = FadeWhenRenderedAsync(TimeSpan.FromMilliseconds(420), 0.95, ignite: true);
            return true;
        });
    }

    /// <summary>Disconnected or failed: the lit knot dims back to the frosted ghost.</summary>
    public void FadeTo(KnotPalette palette, KnotState state)
    {
        if (_sealedForClose) return;
        _presentation.Request(state);
        _palette = palette;
        if (!CanRender) { SettleTarget(); return; }
        StopWeaving();
        if (!PageMotion.AnimationsAllowed) { Apply(palette, state); return; }
        Snapshot();
        _state = state; _progress = state == KnotState.Connecting ? 0.3 : 1;
        Render();
        _ = FadeWhenRenderedAsync(TimeSpan.FromMilliseconds(520), 1.03);
    }

    private async Task FadeWhenRenderedAsync(TimeSpan duration, double scale, bool ignite = false)
    {
        var generation = _renderGeneration;
        await WaitForRenderAsync();
        if (!CanRender || generation != _renderGeneration) return;
        if (!PageMotion.AnimationsAllowed) { ReconcileMotionPreference(); return; }
        CrossFade(duration, scale);
        if (ignite) Ignite();
    }

    public void StopWeaving()
    {
        var timer = _timer;
        _timer = null;
        timer?.Stop();
    }

    private void RunTimer(Func<TimeSpan, bool> frame)
    {
        if (!CanRender) return;
        StopWeaving();
        var started = System.Diagnostics.Stopwatch.GetTimestamp();
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(33);
        timer.Tick += (_, _) =>
        {
            if (!ReferenceEquals(_timer, timer) || !CanRender) return;
            // Cached event-driven value, not an OS query per frame. This
            // prevents another visible motion frame while the event's owner
            // callback is still queued on the same dispatcher.
            if (!PageMotion.AnimationsAllowed) { ReconcileMotionPreference(); return; }
            if (frame(System.Diagnostics.Stopwatch.GetElapsedTime(started))) StopWeaving();
        };
        _timer = timer;
        timer.Start();
    }

    // Keeps what is on screen as the back layer so the next state can fade in over it.
    private void Snapshot()
    {
        _renderGeneration++;
        _fade?.Stop();
        if (_frontBitmap is null) return;
        var copy = new WriteableBitmap(_frontBitmap.PixelWidth, _frontBitmap.PixelHeight);
        using (var from = _frontBitmap.PixelBuffer.AsStream())
        using (var to = copy.PixelBuffer.AsStream()) from.CopyTo(to);
        copy.Invalidate();
        _back.Source = copy;
        _back.Opacity = 1;
        _frontBitmap = null; // the next render allocates a fresh front bitmap
    }

    private void CrossFade(TimeSpan duration, double fromScale)
    {
        _fade?.Stop();
        var story = new Storyboard();
        void Add(DependencyObject target, string property, double from, double to, TimeSpan length)
        {
            var animation = new DoubleAnimation { From = from, To = to, Duration = length, EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut } };
            Storyboard.SetTarget(animation, target);
            Storyboard.SetTargetProperty(animation, property);
            story.Children.Add(animation);
        }
        Add(_front, "Opacity", 0, 1, duration);
        Add(_back, "Opacity", 1, 0, duration + TimeSpan.FromMilliseconds(120));
        if (Math.Abs(fromScale - 1) > 0.001)
        {
            Add(_frontScale, "ScaleX", fromScale, 1, duration + TimeSpan.FromMilliseconds(220));
            Add(_frontScale, "ScaleY", fromScale, 1, duration + TimeSpan.FromMilliseconds(220));
        }
        story.Completed += (_, _) => { if (ReferenceEquals(_fade, story)) _back.Source = null; };
        _fade = story;
        story.Begin();
    }

    // The sun catches: a warm bloom swells and settles while a thin ring ripples outwards.
    private void Ignite()
    {
        if (_palette == default || !CanRender) return;
        var (r, g, b, _) = Appearance.ParseHex(_palette.Sun);
        var sun = global::Windows.UI.Color.FromArgb(255, r, g, b);
        var clear = sun; clear.A = 0;
        var fill = new RadialGradientBrush();
        fill.GradientStops.Add(new GradientStop { Color = sun, Offset = 0 });
        fill.GradientStops.Add(new GradientStop { Color = clear, Offset = 1 });
        _bloom.Fill = fill;
        _ripple.Stroke = new SolidColorBrush(sun);
        PlaceSun();
        var story = new Storyboard();
        void Key(DependencyObject target, string property, params (double At, double Value)[] frames)
        {
            var animation = new DoubleAnimationUsingKeyFrames();
            foreach (var (at, value) in frames)
                animation.KeyFrames.Add(new EasingDoubleKeyFrame
                {
                    KeyTime = TimeSpan.FromMilliseconds(at), Value = value,
                    EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut },
                });
            Storyboard.SetTarget(animation, target);
            Storyboard.SetTargetProperty(animation, property);
            story.Children.Add(animation);
        }
        Key(_bloom, "Opacity", (0, 0), (180, 0.95), (1100, 0));
        Key(_bloomScale, "ScaleX", (0, 0.3), (380, 1.35), (1100, 1.05));
        Key(_bloomScale, "ScaleY", (0, 0.3), (380, 1.35), (1100, 1.05));
        Key(_ripple, "Opacity", (0, 0), (120, 0.8), (900, 0));
        Key(_rippleScale, "ScaleX", (0, 0.6), (900, 2.8));
        Key(_rippleScale, "ScaleY", (0, 0.6), (900, 2.8));
        _ignite?.Stop();
        _ignite = story;
        story.Begin();
    }

    private void PlaceSun()
    {
        var side = Math.Min(ActualWidth, ActualHeight);
        if (side <= 0) return;
        double left = (ActualWidth - side) / 2, top = (ActualHeight - side) / 2;
        Place(_bloom, side * SunRadius * 2 * 2.6);
        Place(_ripple, side * SunRadius * 2);
        void Place(FrameworkElement element, double diameter)
        {
            element.Width = element.Height = diameter;
            element.HorizontalAlignment = HorizontalAlignment.Left;
            element.VerticalAlignment = VerticalAlignment.Top;
            element.Margin = new Thickness(left + side * SunX - diameter / 2, top + side * SunY - diameter / 2, 0, 0);
        }
    }

    private void Render()
    {
        if (_palette == default || !CanRender) return;
        var scale = XamlRoot?.RasterizationScale ?? 1.25;
        var side = ActualWidth > 0 && ActualHeight > 0 ? Math.Min(ActualWidth, ActualHeight) : LogicalSize;
        var pixels = (int)Math.Clamp(Math.Ceiling(side * scale), 160, 1100);
        // One worker and one replaceable pending frame: slow machines never accumulate a
        // backlog, and software rasterization cannot hold up input or the compositor.
        _pendingFrame = new(pixels, _palette, _state, _progress, _renderGeneration);
        if (_renderTask is null || _renderTask.IsCompleted) _renderTask = RenderFramesAsync();
    }

    internal Task WaitForRenderAsync() => _renderTask ?? Task.CompletedTask;

    private void RasterScaleChanged(XamlRoot sender, XamlRootChangedEventArgs args)
    {
        if (_unloaded || !ReferenceEquals(sender, _observedRoot) ||
            Math.Abs(sender.RasterizationScale - _rasterScale) < 0.001) return;
        _rasterScale = sender.RasterizationScale;
        Render();
    }

    private async Task RenderFramesAsync()
    {
        try
        {
            while (_pendingFrame is { } frame)
            {
                _pendingFrame = null;
                var bytes = await Task.Run(() => KnotRenderer.Render(frame.Pixels, frame.Palette, frame.State, frame.Progress));
                if (!_presentation.CanPublish(_unloaded, _sealedForClose, frame.Generation, _renderGeneration) || frame.Palette != _palette || frame.State != _state) continue;
                if (_frontBitmap is null || _frontBitmap.PixelWidth != frame.Pixels)
                {
                    _frontBitmap = new WriteableBitmap(frame.Pixels, frame.Pixels);
                    _front.Source = _frontBitmap;
                }
                bytes.CopyTo(_frontBitmap.PixelBuffer);
                _frontBitmap.Invalidate();
                _paintedState = frame.State;
                _paintedPalette = frame.Palette;
            }
        }
        catch (Exception error) { App.RecordStartupFailure(error); }
    }
}
