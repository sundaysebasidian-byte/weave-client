using System.Collections.ObjectModel;
using System.Collections.Specialized;
using System.Runtime.InteropServices;

namespace Weave.Windows.Core;

// Presentation-only. Names and stable IDs are resolved against the currently
// published library; no URI/provider data or runtime-network claim enters a row.
internal enum RouteLabelState
{
    Direct, Block, Invalid, Unverified, MissingSubscription, EmptySubscription,
    MissingNode, Automatic, Fixed, NamedGroup, MissingGroup, SharedAutomatic,
}
internal sealed record RouteTargetPresentation(RouteKind? Kind, RouteLabelState State,
    string? Subscription = null, string? Node = null)
{
    internal static RouteTargetPresentation Unverified(RouteTarget? target) => target?.Kind switch
    {
        RouteKind.Direct => new(RouteKind.Direct, RouteLabelState.Direct),
        RouteKind.Block => new(RouteKind.Block, RouteLabelState.Block),
        RouteKind.Automatic => new(RouteKind.Automatic, RouteLabelState.Unverified),
        RouteKind.FixedNode => new(RouteKind.FixedNode, RouteLabelState.Unverified),
        RouteKind.NamedGroup => new(RouteKind.NamedGroup, RouteLabelState.Unverified),
        _ => new(target?.Kind, RouteLabelState.Invalid),
    };

    internal string Label(string language)
    {
        if (State == RouteLabelState.Direct) return L.Translate("直连", language);
        if (State == RouteLabelState.Block) return L.Translate("阻止", language);
        if (State == RouteLabelState.Invalid) return L.Translate("分流目标无效", language);
        var kind = L.Translate(Kind == RouteKind.Automatic ? "自动测速" : Kind==RouteKind.NamedGroup ? "策略组" : "固定节点", language);
        var detail = State switch
        {
            RouteLabelState.Automatic or RouteLabelState.NamedGroup => Subscription!,
            RouteLabelState.SharedAutomatic => (Subscription is null ? "" : Subscription + " / ") + L.Translate("全部订阅", language),
            RouteLabelState.MissingGroup => L.Translate("策略组不可用",language),
            // Node first: the actual chosen node remains useful at compact widths.
            RouteLabelState.Fixed => $"{Node} / {Subscription}",
            RouteLabelState.MissingSubscription => L.Translate("订阅不可用", language),
            RouteLabelState.EmptySubscription => L.Format($"{Subscription}（无节点）", language),
            RouteLabelState.MissingNode => $"{L.Translate("固定节点不可用", language)} / {Subscription}",
            _ => L.Translate("订阅列表待核对", language),
        };
        return L.Format($"{kind}：{detail}", language);
    }
}

// One catalog per published subscription snapshot. Reuse the editor's exact
// duplicate-label and duplicate-ID policy; build only referenced node catalogs.
internal sealed class RouteTargetLabelCatalog
{
    private readonly IReadOnlyDictionary<string, SavedRouteEditor.Choice<SubscriptionRecord>> _profiles;
    private readonly Dictionary<string, IReadOnlyDictionary<string, string>> _nodeLabels = new(StringComparer.Ordinal);

    private readonly SubscriptionRecord[] _library;
    private readonly IReadOnlyList<NamedExitGroup>? _groups;
    private readonly Dictionary<string,RouteTargetPresentation> _groupLabels=new(StringComparer.Ordinal);
    internal RouteTargetLabelCatalog(IEnumerable<SubscriptionRecord> subscriptions,IReadOnlyList<NamedExitGroup>? groups=null)
    {
        _library=subscriptions.Where(item=>item is not null).ToArray();
        _profiles=SavedRouteEditor.SubscriptionChoices(_library).ToDictionary(choice=>choice.Value.Id,StringComparer.Ordinal);
        _groups=groups;
    }

    internal RouteTargetPresentation Resolve(RouteTarget? target)
    {
        var fallback = RouteTargetPresentation.Unverified(target);
        if (fallback.State != RouteLabelState.Unverified) return fallback;
        var kind = target!.Kind;
        if(kind==RouteKind.NamedGroup)
        {
            if(_groups is null)return fallback;
            try
            {
                var groupId=NamedExitGroupGraph.RouteGroup(target);
                if(_groupLabels.TryGetValue(groupId,out var prior))return prior;
                _=NamedExitGroupGraph.Resolve(_groups,[groupId],_library);
                return _groupLabels[groupId]=new(kind,RouteLabelState.NamedGroup,_groups.Single(g=>g.Id==groupId).Name);
            }
            catch(InvalidDataException){return new(kind,RouteLabelState.MissingGroup);}
        }
        if (target.IsShared) return new(kind, RouteLabelState.SharedAutomatic, target.Words);
        if (target.SubscriptionId is not { Length: > 0 } id || !_profiles.TryGetValue(id, out var choice))
            return new(kind, RouteLabelState.MissingSubscription);
        if (choice.Value.Nodes is not { Count: > 0 }) return new(kind, RouteLabelState.EmptySubscription, choice.Label);
        if (kind == RouteKind.Automatic) return new(kind, RouteLabelState.Automatic, target.Words is null ? choice.Label : target.Words + " / " + choice.Label);
        if (!_nodeLabels.TryGetValue(id, out var nodes))
        {
            nodes = SavedRouteEditor.NodeChoices(choice.Value.Nodes.Where(item => item is not null)).ToDictionary(item => item.Value.Id,
                item => item.Label, StringComparer.Ordinal);
            _nodeLabels.Add(id, nodes);
        }
        return target.NodeId is { Length: > 0 } nodeId && nodes.TryGetValue(nodeId, out var name)
            ? new(kind, RouteLabelState.Fixed, choice.Label, name)
            : new(kind, RouteLabelState.MissingNode, choice.Label);
    }
}

// Deferred UI-only projection: collapse a burst of collection publications into
// one dispatcher turn. Never invoke presentation subscribers from the durable
// writer's synchronous CollectionChanged event. The UI owns these collections.
internal sealed class RouteTargetLabelProjection : IDisposable
{
    private readonly ObservableCollection<SubscriptionRecord> _profiles;
    private readonly ObservableCollection<WindowsAppRoute> _routes;
    private readonly Func<bool> _isTrusted;
    private readonly Func<Action, bool> _enqueue;
    private readonly Func<IReadOnlyList<NamedExitGroup>?>? _namedGroups;
    private readonly Action? _presentationWarning;
    private readonly Action? _presentationCommitted;
    private readonly HashSet<WindowsAppRoute> _pending = new(ReferenceEqualityComparer.Instance);
    private RouteTargetLabelCatalog? _catalog;
    private bool _catalogDirty = true, _allRows = true, _scheduled, _disposed;
    private bool? _lastTrust;

    internal RouteTargetLabelProjection(ObservableCollection<SubscriptionRecord> profiles,
        ObservableCollection<WindowsAppRoute> routes, Func<bool> isTrusted, Func<Action, bool> enqueue,
        Action? presentationWarning = null, Action? presentationCommitted = null, Func<IReadOnlyList<NamedExitGroup>?>? namedGroups=null)
    {
        _profiles = profiles; _routes = routes; _isTrusted = isTrusted; _enqueue = enqueue;
        _presentationWarning = presentationWarning;
        _presentationCommitted = presentationCommitted;
        _namedGroups=namedGroups;
        _profiles.CollectionChanged += ProfilesChanged;
        _routes.CollectionChanged += RoutesChanged;
        Schedule();
    }

    private void ProfilesChanged(object? sender, NotifyCollectionChangedEventArgs args)
    {
        _catalogDirty = _allRows = true;
        Schedule();
    }

    private void RoutesChanged(object? sender, NotifyCollectionChangedEventArgs args)
    {
        if (args.Action == NotifyCollectionChangedAction.Reset) { _pending.Clear(); _allRows = true; }
        else
        {
            // Retire before admitting replacements; a same-object Replace
            // notification must not erase that row's still-pending projection.
            if (args.Action != NotifyCollectionChangedAction.Move && args.OldItems is { } old)
                foreach (WindowsAppRoute route in old) _pending.Remove(route);
            if ((args.Action is NotifyCollectionChangedAction.Add or NotifyCollectionChangedAction.Replace) && args.NewItems is { } rows)
                foreach (WindowsAppRoute route in rows) _pending.Add(route);
        }
        Schedule();
    }

    internal void RefreshProfileLabels()
    {
        if (_disposed) return;
        _catalogDirty = _allRows = true;
        Schedule();
    }

    internal void RefreshTrust()
    {
        if (_disposed) return;
        if (_lastTrust != _isTrusted()) _catalogDirty = _allRows = true;
        Schedule();
    }

    private void Schedule()
    {
        if (_disposed || _scheduled || _routes.Count == 0 || (!_allRows && !_catalogDirty && _pending.Count == 0)) return;
        _scheduled = true;
        try { if (!_enqueue(Flush)) _scheduled = false; }
        catch (Exception error) when (error is InvalidOperationException or COMException) { _scheduled = false; }
    }

    private void Flush()
    {
        _scheduled = false;
        if (_disposed) return;
        var trusted = _isTrusted();
        bool trustChanged = _lastTrust != trusted;
        bool rebuild = _catalogDirty || trustChanged;
        bool all = _allRows || rebuild;
        _lastTrust = trusted;
        _allRows = _catalogDirty = false;
        // Keep exact current object references, not a name-based stale draft.
        var current = _routes.ToArray();
        var apply = all ? current : current.Where(_pending.Contains).ToArray();
        _pending.Clear();
        if (!trusted) _catalog = null;
        else if (rebuild || _catalog is null) _catalog = new RouteTargetLabelCatalog(_profiles,_namedGroups?.Invoke());
        var catalog = _catalog;
        bool warning = false;
        foreach (var route in apply)
        {
            try { route.ApplyTargetPresentation(catalog?.Resolve(route.Target) ?? RouteTargetPresentation.Unverified(route.Target)); }
            catch (Exception error) when (error is InvalidOperationException or COMException) { warning = true; }
        }
        // One callback after the entire set of actual row labels is updated.
        // Search is a view concern and must not expand per-row work.
        if (!_disposed && apply.Length > 0)
        {
            try { _presentationCommitted?.Invoke(); }
            catch (Exception error) when (error is InvalidOperationException or COMException) { warning = true; }
        }
        if (warning)
        {
            // A UI binding may have become unavailable. The saved data and the
            // route editor's real identity checks are untouched; don't falsely
            // turn an already acknowledged durable write into a save failure.
            try { _presentationWarning?.Invoke(); }
            catch (Exception error) when (error is InvalidOperationException or COMException) { }
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _profiles.CollectionChanged -= ProfilesChanged;
        _routes.CollectionChanged -= RoutesChanged;
        _pending.Clear(); _catalog = null;
    }
}
