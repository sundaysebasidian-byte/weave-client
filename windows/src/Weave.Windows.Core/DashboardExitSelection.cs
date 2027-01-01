namespace Weave.Windows.Core;

internal enum DashboardExitKind { Unknown, Direct, Fixed, Automatic, MissingFixed, Empty, Unselected, NamedGroup, MissingNamedGroup }
internal enum DashboardExitSource { Draft, Starting, Applied, Unknown }

// Presentation of the configured default exit, not an observation of the
// actual route of every flow. Retain the exact record/node identity only for
// historical node tests; freeze the applied subscription name/count.
internal sealed record DashboardExitSelection(DashboardExitKind Kind, bool? UsesTun,
    SubscriptionRecord? Profile = null, ProxyNode? Node = null, string ProfileName = "", int NodeCount = 0)
{
    internal bool? UsesSystemProxy { get; init; } = true;
    internal string? NamedGroupId { get; init; }
    internal NamedExitStrategy? GroupStrategy { get; init; }
    internal IReadOnlyDictionary<string,int> NamedProviderCounts { get; init; } = new Dictionary<string,int>(StringComparer.Ordinal);

    // Freeze a named group's display from the same source snapshot as the
    // actual builder. Resolve exact members and required provider identities.
    // Missing member/group is not another automatic/default exit.
    internal static DashboardExitSelection Named(bool tun, bool systemProxy, string id,
        IReadOnlyCollection<NamedExitGroup> groups, IReadOnlyList<SubscriptionRecord> library)
    {
        try
        {
            var all=NamedExitGroupGraph.Validate(groups);
            if (!all.TryGetValue(id,out var group)) return MissingNamed(tun,systemProxy,id);
            var plan=NamedExitGroupGraph.Resolve(groups,[id],library);
            var providers=plan.RequiredSubscriptions.ToDictionary(
                p=>"provider-"+p,p=>library.Single(record=>record.Id==p).Nodes.Count,StringComparer.Ordinal);
            if (plan.Leaves.Length==0 || providers.Count==0) return MissingNamed(tun,systemProxy,id);
            return new(DashboardExitKind.NamedGroup,tun,ProfileName:group.Name,NodeCount:plan.Leaves.Length)
            { UsesSystemProxy=systemProxy, NamedGroupId=id, GroupStrategy=group.Strategy,
              NamedProviderCounts=providers };
        }
        catch (InvalidDataException) { return MissingNamed(tun,systemProxy,id); }
    }

    private static DashboardExitSelection MissingNamed(bool tun,bool systemProxy,string id) =>
        new(DashboardExitKind.MissingNamedGroup,tun) { UsesSystemProxy=systemProxy, NamedGroupId=id };
    internal IReadOnlyList<string> SubsetMemberIds { get; init; } = Array.Empty<string>();
    internal ConnectionCapture? CaptureScope => UsesTun is { } tun && UsesSystemProxy is { } proxy ? new(tun, proxy) : null;
    internal static DashboardExitSelection Unknown(bool? tun, bool? systemProxy = null) =>
        new(DashboardExitKind.Unknown, tun) { UsesSystemProxy = systemProxy };

    internal static DashboardExitSelection Draft(bool direct, bool tun, bool empty, SubscriptionRecord? profile,
        ProxyNode? node, bool missingFixed)
    {
        if (direct) return new(DashboardExitKind.Direct, tun);
        if (missingFixed && node is null) return new(DashboardExitKind.MissingFixed, tun);
        if (empty) return new(DashboardExitKind.Empty, tun);
        if (node is not null) return new(DashboardExitKind.Fixed, tun, profile, node, profile?.Name ?? "", profile?.Nodes.Count ?? 0);
        return profile is not null ? new(DashboardExitKind.Automatic, tun, profile, null, profile.Name, profile.Nodes.Count)
            : new(DashboardExitKind.Unselected, tun);
    }

    // The same immutable library snapshot, mode and IDs passed to the actual
    // builders, never subsequently read from editable UI controls.
    internal static DashboardExitSelection Capture(RoutingMode mode, bool tun,
        IReadOnlyList<SubscriptionRecord> library, string? profileId, string? nodeId)
    {
        if (mode == RoutingMode.Direct) return new(DashboardExitKind.Direct, tun);
        if (mode is not (RoutingMode.Rule or RoutingMode.Global) || string.IsNullOrEmpty(profileId)) return Unknown(tun);
        var profiles = library.Where(p => p.Id == profileId).Take(2).ToArray();
        if (profiles.Length != 1 || profiles[0].Nodes.Count == 0) return Unknown(tun);
        var profile = profiles[0];
        if (nodeId is null) return new(DashboardExitKind.Automatic, tun, profile, null, profile.Name, profile.Nodes.Count);
        if (nodeId.Length == 0) return Unknown(tun);
        var nodes = profile.Nodes.Where(n => n.Id == nodeId).Take(2).ToArray();
        return nodes.Length == 1 ? new(DashboardExitKind.Fixed, tun, profile, nodes[0], profile.Name, profile.Nodes.Count) : Unknown(tun);
    }
}

internal readonly record struct DashboardExitText(string Title, string Eyebrow, string Protocol, int? Latency,
    string Mode, string? ExitHelp, string? LatencyHelp);

internal readonly record struct DashboardExitView(DashboardExitSelection Selection, DashboardExitSource Source)
{
    internal DashboardExitText Describe(SubscriptionNodeHistory history, string language)
    {
        string T(string key) => L.Translate(key, language);
        var last = LastTest(history);
        var mode = Selection.Kind == DashboardExitKind.Direct ? T("直连") :
            Selection.CaptureScope is { } capture ? T(capture.ShortKey) : "";
        var prefix = Source == DashboardExitSource.Applied ? T("已应用的默认出口") + " · " : "";
        string? latencyHelp = last.HasValue
            ? T(Selection.Kind == DashboardExitKind.Automatic ? "最低历史测速，不代表自动组当前节点。" : "上次节点测速，不代表实时连接延迟。") : null;
        var note = T("这是本次连接已应用的默认出口。分流规则可选择其他路径；编辑选择器不会立即更改连接。");
        var applied = Source == DashboardExitSource.Applied;
        string? AppliedHelp(string detail) => applied ? detail + "\n" + note : null;
        switch (Selection.Kind)
        {
            case DashboardExitKind.Direct:
                return new(T("直连"), "DIRECT", "", null, mode, AppliedHelp(T("直连")), null);
            case DashboardExitKind.Unknown:
                return new(T("出口待确认"), T("无法确认当前会话的默认出口"), "", null, mode, null, null);
            case DashboardExitKind.MissingFixed:
                return new(T("固定节点不可用"), T("请选择固定节点或自动选择"), "", null, mode, null, null);
            case DashboardExitKind.Empty:
                return new(T("尚未连接"), T("请先导入订阅"), "", null, "", null, null);
            case DashboardExitKind.Fixed when Selection.Node is { } node:
                var code = NodeRegion.Code(node);
                var protocol = node.Protocol.ToUpperInvariant();
                // Preserve the short regional headline, but identify the exact
                // node in the applied eyebrow and full tooltip even if two
                // nodes in the same city have identical protocols.
                var eyebrow = Source == DashboardExitSource.Applied ? prefix + node.DisplayName :
                    (code.Length > 0 ? code + " · " : "") + protocol;
                var detail = Selection.ProfileName + " / " + node.DisplayName + " · " + mode;
                return new(NodeRegion.Title(node.Name, code, language == "en"), eyebrow, protocol, last, mode,
                    AppliedHelp(detail), latencyHelp);
            case DashboardExitKind.NamedGroup:
                var strategy = Selection.GroupStrategy switch
                {
                    NamedExitStrategy.Select => T("手动选择"),
                    NamedExitStrategy.Latency => T("最低延迟"),
                    NamedExitStrategy.Failover => T("故障转移"),
                    NamedExitStrategy.LoadBalance => T("负载均衡"),
                    _ => ""
                };
                var groupDetail = Selection.ProfileName + " · " + strategy + " · " +
                    L.Format($"限定 {Selection.NodeCount} 个节点",language);
                // The title does not imply a particular active leaf; the
                // complete authored name remains in the configured exit text.
                return new(T("策略组"),prefix+groupDetail,"",null,mode,AppliedHelp(groupDetail+" · "+mode),null);
            case DashboardExitKind.MissingNamedGroup:
                return new(T("策略组不可用"),T("请重新选择策略组或修复成员"),"",null,mode,null,null);
            case DashboardExitKind.Automatic:
                return new(T("自动"), prefix + "AUTO · " + Selection.ProfileName, "", last, mode,
                    AppliedHelp(T("自动") + " · " + Selection.ProfileName + " · " + mode +
                        (Selection.SubsetMemberIds.Count>0 ? " · "+L.Format($"限定 {Selection.SubsetMemberIds.Count} 个节点",language) : "")), latencyHelp);
            default:
                return new(T("尚未连接"), "", "", null, mode, null, null);
        }
    }

    // An automatic group's lowest historical result cannot identify the
    // selected node of a live group. Keep that recommendation only at rest.
    internal int? LastTest(SubscriptionNodeHistory history)
    {
        if (Selection.Profile is not { } profile) return null;
        if (Selection.Kind == DashboardExitKind.Fixed && Selection.Node is { } node && profile.Nodes.Contains(node))
        {
            var sample = history.For(profile).Latest(node.Id);
            return sample.Tested ? sample.Last : null;
        }
        if (Selection.Kind != DashboardExitKind.Automatic || Source != DashboardExitSource.Draft) return null;
        var prior = history.For(profile);
        int? best = null;
        foreach (var n in profile.Nodes)
        {
            if (Selection.SubsetMemberIds.Count>0 && !Selection.SubsetMemberIds.Contains(n.Id,StringComparer.Ordinal)) continue;
            var (tested, last) = prior.Latest(n.Id);
            if (tested && last is int ms && (best is null || ms < best)) best = ms;
        }
        return best;
    }
}

// Owned by the connection model. Endpoint equality is deliberately reference
// identity: identical ports/metadata after reconnect are a different session.
internal sealed class SessionDashboardExit
{
    private sealed record Snapshot(ConnectionEndpoint Endpoint, DashboardExitSelection Selection);
    private Snapshot? _snapshot;

    internal void Publish(ConnectionEndpoint endpoint, DashboardExitSelection selection)
    {
        var matching = selection.UsesTun == endpoint.RequiresTun && selection.UsesSystemProxy == endpoint.UseSystemProxy &&
            (selection.Kind == DashboardExitKind.Direct
                ? endpoint.ProviderNodeCounts.Count == 0
                : selection.Kind == DashboardExitKind.NamedGroup
                    ? selection.NodeCount>0 && selection.NamedGroupId is not null && selection.NamedProviderCounts.Count>0 &&
                        selection.NamedProviderCounts.All(p=>endpoint.ProviderNodeCounts.TryGetValue(p.Key,out var namedCount)&&namedCount==p.Value)
                : selection.Kind is DashboardExitKind.Fixed or DashboardExitKind.Automatic &&
                    selection.Profile is { } profile &&
                    endpoint.ProviderNodeCounts.TryGetValue("provider-" + profile.Id, out var count) && count == selection.NodeCount);
        var bound = matching ? selection : DashboardExitSelection.Unknown(endpoint.RequiresTun, endpoint.UseSystemProxy);
        Volatile.Write(ref _snapshot, new Snapshot(endpoint, bound));
    }

    internal void Retire() => Volatile.Write(ref _snapshot, null);

    // Null means disconnected/idle: only then may the UI describe its draft.
    internal DashboardExitView? Resolve(bool connected, ConnectionEndpoint? endpoint, bool connecting,
        DashboardExitSelection? pending)
    {
        if (connected && endpoint is not null)
        {
            var snapshot = Volatile.Read(ref _snapshot);
            if (snapshot is not null && ReferenceEquals(endpoint, snapshot.Endpoint) &&
                ReferenceEquals(snapshot, Volatile.Read(ref _snapshot)) && snapshot.Selection.Kind != DashboardExitKind.Unknown)
                return new DashboardExitView(snapshot.Selection, DashboardExitSource.Applied);
            return new DashboardExitView(DashboardExitSelection.Unknown(endpoint.RequiresTun, endpoint.UseSystemProxy), DashboardExitSource.Unknown);
        }
        if (connecting)
            return new DashboardExitView(pending ?? DashboardExitSelection.Unknown(null), pending is null || pending.Kind == DashboardExitKind.Unknown
                ? DashboardExitSource.Unknown : DashboardExitSource.Starting);
        if (connected)
            return new DashboardExitView(DashboardExitSelection.Unknown(null), DashboardExitSource.Unknown);
        return null;
    }
}
