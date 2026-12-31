using Weave.Windows.Core;

namespace Weave.Windows;

/// <summary>What the tray menu needs to know about the window right now.</summary>
internal readonly record struct TrayState(bool Connected, bool Connecting, bool Busy,
    CancellationTokenSource? ReconnectStopOwner = null, bool ReconnectCancellationRequested = false,
    CancellationTokenSource? ConnectOwner = null, ConnectionEndpoint? Endpoint = null, long NetworkRevision = 0,
    bool QuickExitAvailable = false, TrayDraft? ApplyDraft = null)
{
    internal string ToggleLabel => ReconnectStopOwner is not null
        ? L.T(ReconnectCancellationRequested ? "等待停止完成" : "取消重新连接")
        : L.T(Connecting ? "取消连接" : Connected ? "断开连接" : "连接");

    internal bool CanApply => ApplyDraft is not null && Connected && !Connecting && !Busy &&
        ReconnectStopOwner is null && ConnectOwner is null && Endpoint is not null;
    internal bool SameApplyAction(TrayState current) => CanApply && current.CanApply && SameStableAction(current) &&
        ApplyDraft!.Matches(current.ApplyDraft!);

    // Native popup menus can remain open through a different session. An
    // ordinary action must still refer to the same reference, not a value-equal
    // replacement endpoint or an idle state after a complete connect cycle.
    internal bool SameStableAction(TrayState current) => !Busy && !current.Busy &&
        !Connecting && !current.Connecting && ReconnectStopOwner is null && current.ReconnectStopOwner is null &&
        ConnectOwner is null && current.ConnectOwner is null && Connected == current.Connected &&
        NetworkRevision == current.NetworkRevision && ReferenceEquals(Endpoint, current.Endpoint);
}

// The former menu can remain open during a scheduled replacement, new
// selection or rule edit. Bind Apply to the exact draft the menu represented.
// Record equality is insufficient for an equal-valued replacement reference.
internal sealed record TrayDraft(Preferences Preference, SubscriptionRecord? Subscription, ProxyNode? Node,
    WindowsAppRoute[] Routes, ServiceRoute[] Services)
{
    internal bool Matches(TrayDraft other) =>
        Preference == other.Preference && ReferenceEquals(Subscription, other.Subscription) && ReferenceEquals(Node, other.Node) &&
        Routes.SequenceEqual(other.Routes, ReferenceEqualityComparer.Instance) &&
        Services.SequenceEqual(other.Services, ReferenceEqualityComparer.Instance);
}
