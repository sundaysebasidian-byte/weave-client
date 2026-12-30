namespace Weave.Windows.Core.Tests;

public sealed class DashboardExitSelectionTests
{
    private static ProxyNode Node(string id, string name) => new() { Id = id, Name = name, RawName = name, Protocol = "ss" };
    private static SubscriptionRecord Profile(string id, string name, params ProxyNode[] nodes) => new()
    { Id = id, Name = name, Source = "synthetic", Payload = "", ProviderYaml = "", Nodes = nodes.ToList() };
    private static ConnectionEndpoint Endpoint(bool tun, params (string id, int count)[] counts) =>
        new(12345, tun, counts.ToDictionary(item => "provider-" + item.id, item => item.count));
    private static DashboardExitView View(SessionDashboardExit session, bool connected, ConnectionEndpoint? endpoint,
        DashboardExitSelection draft, bool connecting = false, DashboardExitSelection? pending = null) =>
        session.Resolve(connected, endpoint, connecting, pending) ?? new(draft, DashboardExitSource.Draft);

    [Fact]
    public void FixedLiveDefaultSurvivesDraftNodeAndTransportChange()
    {
        var a = Node("one", "Applied London");
        var b = Node("two", "Draft Tokyo");
        var record = Profile("alpha", "Original", a, b);
        var session = new SessionDashboardExit();
        var endpoint = Endpoint(true, ("alpha", 2));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Rule, true, [record], record.Id, a.Id));
        var draft = DashboardExitSelection.Draft(false, false, false, record, b, false);
        var view = View(session, true, endpoint, draft);
        Assert.Equal(DashboardExitSource.Applied, view.Source);
        Assert.Same(a, view.Selection.Node);
        Assert.True(view.Selection.UsesTun);
        var h = new SubscriptionNodeHistory();
        h.For(record).Record(a.Id, 34); h.For(record).Record(b.Id, 2);
        Assert.Equal(34, view.LastTest(h));
    }

    [Fact]
    public void LiveProxyDoesNotBecomeDirectWhenOnlyDraftIsDirect()
    {
        var record = Profile("alpha", "A", Node("same", "Applied London"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(true, ("alpha", 1));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Global, true, [record], record.Id, "same"));
        var view = View(session, true, endpoint, DashboardExitSelection.Draft(true, false, false, record, null, false));
        Assert.Equal(DashboardExitKind.Fixed, view.Selection.Kind);
        Assert.True(view.Selection.UsesTun);
    }

    [Fact]
    public void ActualDirectIgnoresInstalledAndDraftProfiles()
    {
        var record = Profile("alpha", "A", Node("same", "Draft Beijing"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false);
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Direct, false, [record], record.Id, "same"));
        var view = View(session, true, endpoint, DashboardExitSelection.Draft(false, true, false, record, record.Nodes[0], false));
        Assert.Equal(DashboardExitKind.Direct, view.Selection.Kind);
        Assert.False(view.Selection.UsesTun);
        Assert.Null(view.Selection.Node); Assert.Null(view.Selection.Profile);
    }

    [Fact]
    public void SameIdNewCatalogDoesNotReplaceLiveDefaultOrBorrowHistory()
    {
        var old = Profile("same", "Applied", Node("same", "Old Berlin"));
        var replacement = Profile("same", "Replacement", Node("same", "New Paris"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false, ("same", 1));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Rule, false, [old], old.Id, "same"));
        var h = new SubscriptionNodeHistory(); h.For(replacement).Record("same", 2); h.For(old).Record("same", 19);
        var view = View(session, true, endpoint, DashboardExitSelection.Draft(false, false, false, replacement, replacement.Nodes[0], false));
        Assert.Same(old, view.Selection.Profile); Assert.Same(old.Nodes[0], view.Selection.Node);
        Assert.Equal("Applied", view.Selection.ProfileName);
        Assert.Equal(19, view.LastTest(h));
        h.Forget(old);
        Assert.Null(view.LastTest(h));
    }

    [Fact]
    public void DeletedOrMissingDraftDoesNotEraseAppliedExit()
    {
        var old = Profile("old", "Applied", Node("a", "Oslo"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false, ("old", 1));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Global, false, [old], old.Id, "a"));
        var view = View(session, true, endpoint, DashboardExitSelection.Draft(false, true, true, null, null, true));
        Assert.Equal(DashboardExitKind.Fixed, view.Selection.Kind); Assert.Same(old.Nodes[0], view.Selection.Node);
    }

    [Fact]
    public void AutomaticLiveGroupNeverClaimsMinimumHistoricalTestIsActualExit()
    {
        var record = Profile("alpha", "Applied", Node("a", "London"), Node("b", "Tokyo"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false, ("alpha", 2));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Rule, false, [record], record.Id, null));
        var h = new SubscriptionNodeHistory(); h.For(record).Record("a", 34); h.For(record).Record("b", 2);
        var auto = DashboardExitSelection.Draft(false, false, false, record, null, false);
        var view = View(session, true, endpoint, auto);
        Assert.Equal(DashboardExitKind.Automatic, view.Selection.Kind);
        Assert.Null(view.Selection.Node); Assert.Null(view.LastTest(h));
        Assert.Equal(2, View(session, false, null, auto).LastTest(h));
    }

    [Fact]
    public void AutomaticAppliedNameIsFrozenDespiteRenameDraft()
    {
        var old = Profile("same", "Applied name", Node("a", "Oslo"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false, ("same", 1));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Rule, false, [old], old.Id, null));
        old.Name = "Edited name";
        Assert.Equal("Applied name", View(session, true, endpoint, DashboardExitSelection.Draft(false, false, false, old, null, false)).Selection.ProfileName);
    }

    [Fact]
    public void PendingStartupUsesPreparedSnapshotNotNewDraft()
    {
        var old = Profile("old", "Applied", Node("a", "Oslo"));
        var pending = DashboardExitSelection.Capture(RoutingMode.Rule, true, [old], old.Id, "a");
        var draft = DashboardExitSelection.Draft(true, false, false, null, null, false);
        var session = new SessionDashboardExit();
        var view = View(session, false, null, draft, true, pending);
        Assert.Equal(DashboardExitSource.Starting, view.Source); Assert.Same(pending, view.Selection);
        Assert.Same(pending, View(session, true, null, draft, true, pending).Selection);
        Assert.Equal(DashboardExitSource.Draft, View(session, false, null, draft).Source);
    }

    [Fact]
    public void MissingPendingPlanCannotBorrowNewDraft()
    {
        var draft = DashboardExitSelection.Draft(true, true, false, null, null, false);
        Assert.Equal(DashboardExitKind.Unknown, View(new SessionDashboardExit(), false, null, draft, true).Selection.Kind);
    }

    [Fact]
    public void ConnectedWithoutBoundEndpointNeverClaimsDraft()
    {
        var draft = DashboardExitSelection.Draft(true, true, false, null, null, false);
        var session = new SessionDashboardExit();
        var view = View(session, true, Endpoint(false), draft);
        Assert.Equal(DashboardExitSource.Unknown, view.Source); Assert.Equal(DashboardExitKind.Unknown, view.Selection.Kind);
        Assert.False(view.Selection.UsesTun);
        Assert.Null(View(session, true, null, draft).Selection.UsesTun);
    }

    [Fact]
    public void SamePortAndMetadataReplacementDoesNotInheritOldDefault()
    {
        var old = Profile("alpha", "Applied", Node("a", "Oslo"));
        var session = new SessionDashboardExit(); var first = Endpoint(false, ("alpha", 1));
        var second = first with { };
        Assert.Equal(first, second); Assert.NotSame(first, second);
        session.Publish(first, DashboardExitSelection.Capture(RoutingMode.Rule, false, [old], old.Id, "a"));
        var draft = DashboardExitSelection.Draft(false, false, false, old, old.Nodes[0], false);
        Assert.Equal(DashboardExitKind.Unknown, View(session, true, second, draft).Selection.Kind);
        var newRecord = Profile("alpha", "New", Node("a", "New city"));
        session.Publish(second, DashboardExitSelection.Capture(RoutingMode.Global, false, [newRecord], "alpha", "a"));
        Assert.Same(newRecord, View(session, true, second, draft).Selection.Profile);
        Assert.Equal(DashboardExitKind.Unknown, View(session, true, first, draft).Selection.Kind);
    }

    [Fact]
    public void RetireClearsBoundDefaultAndIdleRestoresDraft()
    {
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false);
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Direct, false, [], null, null));
        var draft = DashboardExitSelection.Draft(false, true, false, null, null, true);
        Assert.Equal(DashboardExitKind.Direct, View(session, true, endpoint, draft).Selection.Kind);
        session.Retire();
        Assert.Equal(DashboardExitKind.Unknown, View(session, true, endpoint, draft).Selection.Kind);
        Assert.Same(draft, View(session, false, null, draft).Selection);
    }

    [Fact]
    public void PositivePublishedEndpointTakesPriorityOverPendingOnceReady()
    {
        var record = Profile("alpha", "Applied", Node("a", "Oslo"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false, ("alpha", 1));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Rule, false, [record], record.Id, "a"));
        var pending = DashboardExitSelection.Capture(RoutingMode.Direct, true, [], null, null);
        var draft = DashboardExitSelection.Draft(true, true, false, null, null, false);
        Assert.Same(record, View(session, true, endpoint, draft, true, pending).Selection.Profile);
    }

    [Theory]
    [InlineData("missing", "a")]
    [InlineData("alpha", "missing")]
    [InlineData("alpha", "")]
    [InlineData(null, "a")]
    public void InvalidCaptureDoesNotInventAutomaticOrFixed(string? profileId, string? nodeId)
    {
        var old = Profile("alpha", "A", Node("a", "Oslo"));
        Assert.Equal(DashboardExitKind.Unknown, DashboardExitSelection.Capture(RoutingMode.Rule, true, [old], profileId, nodeId).Kind);
    }

    [Fact]
    public void DuplicateProfileOrNodeIdsDoNotBindAnArbitraryDefault()
    {
        var old = Profile("alpha", "A", Node("a", "Oslo"), Node("a", "Rome"));
        Assert.Equal(DashboardExitKind.Unknown, DashboardExitSelection.Capture(RoutingMode.Rule, false, [old], "alpha", "a").Kind);
        Assert.Equal(DashboardExitKind.Unknown, DashboardExitSelection.Capture(RoutingMode.Rule, false, [old, Profile("alpha", "B", Node("a", "Berlin"))], "alpha", null).Kind);
    }

    [Theory]
    [InlineData(true, 1)]
    [InlineData(false, 2)]
    [InlineData(false, 0)]
    public void InconsistentActualPublishedMetadataIsUnknown(bool endpointTun, int count)
    {
        var record = Profile("alpha", "Applied", Node("a", "Oslo"));
        var session = new SessionDashboardExit(); var endpoint = Endpoint(endpointTun, ("alpha", count));
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Rule, false, [record], "alpha", "a"));
        var draft = DashboardExitSelection.Draft(false, true, false, record, record.Nodes[0], false);
        var view = View(session, true, endpoint, draft);
        Assert.Equal(DashboardExitKind.Unknown, view.Selection.Kind); Assert.Equal(endpointTun, view.Selection.UsesTun);
    }

    [Fact]
    public void DirectPublicationWithUnexpectedProvidersIsUnverified()
    {
        var session = new SessionDashboardExit(); var endpoint = Endpoint(false, ("alpha", 1));
        var direct = DashboardExitSelection.Capture(RoutingMode.Direct, false, [], null, null);
        session.Publish(endpoint, direct);
        Assert.Equal(DashboardExitKind.Unknown, View(session, true, endpoint, direct).Selection.Kind);
    }

    [Theory]
    [InlineData(false, false, true, "MissingFixed")]
    [InlineData(false, true, false, "Empty")]
    [InlineData(false, false, false, "Unselected")]
    [InlineData(true, false, true, "Direct")]
    public void IdleDraftBehaviorRemains(bool direct, bool empty, bool missing, string kind)
    {
        var draft = DashboardExitSelection.Draft(direct, false, empty, null, null, missing);
        var view = View(new SessionDashboardExit(), false, null, draft);
        Assert.Equal(DashboardExitSource.Draft, view.Source); Assert.Equal(kind, view.Selection.Kind.ToString());
    }

    [Theory]
    [InlineData("en", "Applied default exit", "Last recorded node test", "System proxy")]
    [InlineData("zh-CN", "已应用的默认出口", "上次节点测速", "系统代理")]
    public void ActualPureTextIdentifiesExactAppliedNodeNotSameCityDraft(string language, string prefix, string latencyHelp, string mode)
    {
        var old = Profile("alpha", "Applied library", Node("a","Tokyo 01"), Node("b","Tokyo 02"));
        var endpoint = Endpoint(false, ("alpha",2));
        var session = new SessionDashboardExit();
        session.Publish(endpoint, DashboardExitSelection.Capture(RoutingMode.Global,false,[old],"alpha","a"));
        var history = new SubscriptionNodeHistory();
        history.For(old).Record("a", 31);history.For(old).Record("b", 2);
        var current = View(session,true,endpoint,DashboardExitSelection.Draft(false,true,false,old,old.Nodes[1],false))
            .Describe(history,language);
        Assert.Contains(prefix,current.Eyebrow);
        Assert.Contains("Tokyo 01",current.Eyebrow);
        Assert.DoesNotContain("Tokyo 02",current.Eyebrow);
        Assert.Contains("Applied library / Tokyo 01",current.ExitHelp!);
        Assert.DoesNotContain("Tokyo 02",current.ExitHelp!);
        Assert.Contains(latencyHelp,current.LatencyHelp!);
        Assert.Equal("SS",current.Protocol); Assert.Equal(31,current.Latency); Assert.Equal(mode,current.Mode);
    }

    [Theory]
    [InlineData("en", "Auto", "Exit unconfirmed")]
    [InlineData("zh-CN", "自动", "出口待确认")]
    public void ActualPureTextRemainsTruthfulForAutomaticAndUnboundEndpoint(string language,string automatic,string unknown)
    {
        var profile=Profile("a","Applied",Node("n","Tokyo 01"));
        var draft=DashboardExitSelection.Draft(false,true,false,profile,profile.Nodes[0],false);
        var session=new SessionDashboardExit();var endpoint=Endpoint(false,("a",1));
        session.Publish(endpoint,DashboardExitSelection.Capture(RoutingMode.Rule,false,[profile],"a",null));
        var history=new SubscriptionNodeHistory();history.For(profile).Record("n",1);
        var auto=View(session,true,endpoint,draft).Describe(history,language);
        Assert.Equal(automatic,auto.Title);Assert.Null(auto.Latency);Assert.Null(auto.LatencyHelp);Assert.Contains("Applied",auto.Eyebrow);
        var stale=View(session,true,endpoint with {},draft).Describe(history,language);
        Assert.Equal(unknown,stale.Title);Assert.Null(stale.Latency);Assert.Empty(stale.Protocol);Assert.Null(stale.ExitHelp);
    }
}
