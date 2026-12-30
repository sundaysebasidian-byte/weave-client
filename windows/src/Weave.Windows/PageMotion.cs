using System.Numerics;
using System.Runtime.CompilerServices;
using UISettings = global::Windows.UI.ViewManagement.UISettings;
using Microsoft.UI.Composition;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Hosting;

namespace Weave.Windows;

/// <summary>
/// Page entrance motion. Everything here is a Composition implicit animation: it runs on the compositor thread,
/// never touches layout and costs nothing per frame on the UI thread.
/// </summary>
internal static class PageMotion
{
    private static readonly MotionPreference Preference = new(AnimationsEnabled());
    private static readonly ConditionalWeakTable<UIElement, EntranceRegistration> Entrances = new();
    private static readonly UISettings? Settings;

    static PageMotion()
    {
        try
        {
            Settings = new UISettings();
            Settings.AnimationsEnabledChanged += OnAnimationsEnabledChanged;
            Preference.Refresh(ReadLivePreference);
        }
        catch (Exception)
        {
            if (Settings is not null)
                try { Settings.AnimationsEnabledChanged -= OnAnimationsEnabledChanged; } catch (Exception) { }
            Settings = null; // preserve the original startup fallback
        }
    }

    /// <summary>Live Windows accessibility animation preference, read from a cached event-driven value.</summary>
    internal static bool AnimationsAllowed => Preference.Enabled;

    private static void OnAnimationsEnabledChanged(UISettings sender, global::Windows.UI.ViewManagement.UISettingsAnimationsEnabledChangedEventArgs args) =>
        Preference.Refresh(ReadLivePreference);

    private static bool ReadLivePreference()
    {
        try { if (Settings is not null) return Settings.AnimationsEnabled; }
        catch (Exception) { }
        // A failed live event read must not re-enable motion when the last
        // known user preference was reduced motion.
        return TryReadLegacyPreference(out var allowed) ? allowed : Preference.Enabled;
    }

    internal static IDisposable Observe(UIElement owner, Action<UIElement, bool> apply)
    {
        Microsoft.UI.Dispatching.DispatcherQueue? queue;
        try { queue = owner.DispatcherQueue; }
        catch (Exception) { queue = null; }
        return Preference.Observe(owner, action => queue is not null && queue.TryEnqueue(() => action()), apply);
    }

    // Windows' "Show animations" switch (SPI_GETCLIENTAREAANIMATION). If it cannot be read, motion stays on.
    private static bool AnimationsEnabled() => !TryReadLegacyPreference(out var allowed) || allowed;

    private static bool TryReadLegacyPreference(out bool allowed)
    {
        allowed = false;
        try
        {
            var enabled = 1;
            if (!SystemParametersInfo(0x1042, 0, ref enabled, 0)) return false;
            allowed = enabled != 0;
            return true;
        }
        catch (Exception) { return false; }
    }

    [System.Runtime.InteropServices.DllImport("user32.dll", EntryPoint = "SystemParametersInfoW")]
    private static extern bool SystemParametersInfo(uint action, uint parameter, ref int value, uint flags);

    /// <summary>Fade and rise when <paramref name="element"/> becomes visible. <paramref name="order"/> staggers siblings.</summary>
    public static void Entrance(UIElement element, int order)
    {
        // The pages are registered before first display. Keep only a weak
        // target and scalar order, and replace any earlier registration.
        try
        {
            if (Entrances.TryGetValue(element, out var previous))
            {
                previous.Dispose(element);
                Entrances.Remove(element);
            }
            Entrances.Add(element, new EntranceRegistration(element, order));
        }
        catch (Exception) { /* Decoration registration unavailable. */ }
        ApplyEntrance(element, order, AnimationsAllowed);
    }

    private sealed class EntranceRegistration
    {
        private readonly int _order;
        private IDisposable? _observation;
        private bool _disposed;

        internal EntranceRegistration(UIElement owner, int order)
        {
            _order = order;
            if (owner is FrameworkElement framework)
            {
                framework.Loaded += Loaded;
                framework.Unloaded += Unloaded;
            }
            Attach(owner);
        }

        private void Attach(UIElement owner)
        {
            if (_disposed || _observation is not null) return;
            _observation = Observe(owner, ApplyNotification);
        }

        private void ApplyNotification(UIElement owner, bool enabled)
        {
            if (_disposed || (owner is FrameworkElement framework && !framework.IsLoaded)) return;
            ApplyEntrance(owner, _order, enabled);
        }

        private void Loaded(object sender, RoutedEventArgs args)
        {
            if (_disposed || sender is not UIElement owner) return;
            Attach(owner);
            ApplyEntrance(owner, _order, AnimationsAllowed);
        }

        private void Unloaded(object sender, RoutedEventArgs args)
        {
            _observation?.Dispose();
            _observation = null;
            if (!_disposed && sender is UIElement owner) ApplyEntrance(owner, _order, false);
        }

        internal void Dispose(UIElement owner)
        {
            _disposed = true;
            _observation?.Dispose();
            _observation = null;
            if (owner is FrameworkElement framework)
            {
                framework.Loaded -= Loaded;
                framework.Unloaded -= Unloaded;
            }
        }
    }

    private static void ApplyEntrance(UIElement element, int order, bool enabled)
    {
        try
        {
            if (!enabled)
            {
                ElementCompositionPreview.SetImplicitShowAnimation(element, null!);
                return;
            }
            var compositor = ElementCompositionPreview.GetElementVisual(element).Compositor;
            ElementCompositionPreview.SetIsTranslationEnabled(element, true);
            // Fluent "decelerate": quick start, soft landing.
            var easing = compositor.CreateCubicBezierEasingFunction(new Vector2(0.1f, 0.9f), new Vector2(0.2f, 1f));
            var delay = TimeSpan.FromMilliseconds(Math.Clamp(order, 0, 4) * 40);

            var fade = compositor.CreateScalarKeyFrameAnimation();
            fade.Target = "Opacity";
            fade.InsertKeyFrame(0f, 0f);
            fade.InsertKeyFrame(1f, 1f, easing);
            fade.Duration = TimeSpan.FromMilliseconds(240);
            fade.DelayTime = delay;
            fade.DelayBehavior = AnimationDelayBehavior.SetInitialValueBeforeDelay;

            // Keep the card's own elevation (Translation.Z drives ThemeShadow depth) while sliding on Y.
            var rest = new Vector3(0f, 0f, element.Translation.Z);
            var rise = compositor.CreateVector3KeyFrameAnimation();
            rise.Target = "Translation";
            rise.InsertKeyFrame(0f, new Vector3(0f, 12f, rest.Z));
            rise.InsertKeyFrame(1f, rest, easing);
            rise.Duration = TimeSpan.FromMilliseconds(320);
            rise.DelayTime = delay;
            rise.DelayBehavior = AnimationDelayBehavior.SetInitialValueBeforeDelay;

            var group = compositor.CreateAnimationGroup();
            group.Add(fade);
            group.Add(rise);
            ElementCompositionPreview.SetImplicitShowAnimation(element, group);
        }
        catch (Exception) { /* Motion is decoration; never let it block the UI. */ }
    }
}


// Thread-safe preference and weak UI registrations. No platform API or UI
// work under the gate; each owning dispatcher receives at most one pending
// callback, which reads the latest preference rather than a stale event value.
internal sealed class MotionPreference
{
    private readonly object _gate = new();
    private readonly List<IRegistration> _listeners = new();
    private int _enabled;
    private long _readGeneration;

    internal MotionPreference(bool initial) => _enabled = initial ? 1 : 0;
    internal bool Enabled => Volatile.Read(ref _enabled) != 0;

    internal void Refresh(Func<bool> read)
    {
        var generation = Interlocked.Increment(ref _readGeneration);
        bool enabled;
        try { enabled = read(); }
        catch (Exception) { return; } // keep last known preference on read failure
        IRegistration[] listeners;
        lock (_gate)
        {
            if (generation != Volatile.Read(ref _readGeneration) || enabled == Enabled) return;
            Volatile.Write(ref _enabled, enabled ? 1 : 0);
            _listeners.RemoveAll(static item => !item.Alive);
            listeners = _listeners.ToArray();
        }
        foreach (var registration in listeners) registration.Queue();
    }

    // Callers supply the owning dispatch queue and an owner-argument callback
    // which must not capture that owner. Registration owns only a weak target.
    internal IDisposable Observe<T>(T target, Func<Action, bool> enqueue, Action<T, bool> apply) where T : class
    {
        var registration = new Registration<T>(this, target, enqueue, apply);
        lock (_gate)
        {
            _listeners.RemoveAll(static item => !item.Alive);
            _listeners.Add(registration);
        }
        return registration;
    }

    private void Remove(IRegistration registration)
    {
        lock (_gate) _listeners.Remove(registration);
    }

    private interface IRegistration
    {
        bool Alive { get; }
        void Queue();
    }

    private sealed class Registration<T>(MotionPreference source, T target, Func<Action, bool> enqueue, Action<T, bool> apply)
        : IRegistration, IDisposable where T : class
    {
        private readonly WeakReference<T> _target = new(target);
        private int _queued, _disposed;
        public bool Alive => Volatile.Read(ref _disposed) == 0 && _target.TryGetTarget(out _);

        public void Queue()
        {
            if (!Alive || Interlocked.Exchange(ref _queued, 1) != 0) return;
            try
            {
                if (enqueue(Deliver)) return;
            }
            catch (Exception error) { System.Diagnostics.Debug.WriteLine("Motion dispatcher unavailable: " + error.GetType().Name); }
            Interlocked.Exchange(ref _queued, 0);
        }

        private void Deliver()
        {
            Interlocked.Exchange(ref _queued, 0);
            if (Volatile.Read(ref _disposed) != 0 || !_target.TryGetTarget(out var current)) return;
            try { apply(current, source.Enabled); }
            catch (Exception error) { System.Diagnostics.Debug.WriteLine("Motion update unavailable: " + error.GetType().Name); }
        }

        public void Dispose()
        {
            if (Interlocked.Exchange(ref _disposed, 1) == 0) source.Remove(this);
        }
    }
}
