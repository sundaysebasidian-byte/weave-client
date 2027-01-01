using System.Collections.ObjectModel;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class RouteTargetLabelsTests
{
    private static ProxyNode Node(string id,string name) => new(){Id=id,Name=name,RawName="raw",Protocol="http"};
    private static SubscriptionRecord Profile(string id,string name,params ProxyNode[] nodes) => new()
    {
        Id=id,Name=name,Source="https://private.invalid/token-not-visible",Payload="secret-payload",
        ProviderYaml="secret-provider",Nodes=nodes.ToList(),
    };
    private static WindowsAppRoute Rule(string process,RouteTarget target)=>new(){ProcessName=process,DisplayName=process,Target=target};

    [Theory]
    [InlineData(null, "Lowest latency: All subscriptions", "自动测速：全部订阅")]
    [InlineData("HK", "Lowest latency: HK / All subscriptions", "自动测速：HK / 全部订阅")]
    public void SharedLabelFollowsLanguageChangesWithoutRebuildingTheCatalog(string? words, string en, string zh)
    {
        var label = new RouteTargetLabelCatalog([]).Resolve(RouteTarget.Automatic(RouteTarget.AllSubscriptions, words));
        Assert.Equal(en, label.Label("en"));
        Assert.Equal(zh, label.Label("zh-CN"));
        Assert.Equal(en, label.Label("en"));
    }

    [Fact]
    public void FixedAndAutomaticDisplayExactStableTargetsAndLocalizeOnlyOwnedWords()
    {
        var a=Profile("a","我的 {Provider}",Node("n1","🇯🇵 节点 A"));
        var b=Profile("b","Other",Node("n2","Node B"));
        var c=new RouteTargetLabelCatalog([a,b]);
        var first=c.Resolve(RouteTarget.Fixed("a","n1"));
        var second=c.Resolve(RouteTarget.Fixed("b","n2"));
        Assert.Equal("Specific node: 🇯🇵 节点 A / 我的 {Provider}",first.Label("en"));
        Assert.Equal("固定节点：🇯🇵 节点 A / 我的 {Provider}",first.Label("zh-CN"));
        Assert.NotEqual(first.Label("en"),second.Label("en"));
        Assert.Equal("Lowest latency: 我的 {Provider}",c.Resolve(RouteTarget.Automatic("a")).Label("en"));
        Assert.DoesNotContain("private.invalid", first.Label("en"));
        Assert.DoesNotContain("secret", first.Label("en"));
    }

    [Fact]
    public void DuplicateStableLabelsReuseExactEditorChoices()
    {
        var a=Profile("p1","Same",Node("n1","Node"),Node("n2","Node"));
        var b=Profile("p2","same",Node("n1","Node"),Node("n2","Node"));
        var c=new RouteTargetLabelCatalog([a,b]);
        var options=SavedRouteEditor.SubscriptionChoices([a,b]);
        var nodes=SavedRouteEditor.NodeChoices(b.Nodes);
        Assert.Equal($"Specific node: {nodes[1].Label} / {options[1].Label}",c.Resolve(RouteTarget.Fixed("p2","n2")).Label("en"));
        Assert.NotEqual(c.Resolve(RouteTarget.Fixed("p1","n2")).Label("en"),c.Resolve(RouteTarget.Fixed("p2","n1")).Label("en"));
    }

    [Theory]
    [InlineData(0,"Lowest latency: Subscription unavailable","自动测速：订阅不可用")]
    [InlineData(1,"Specific node: Subscription unavailable","固定节点：订阅不可用")]
    public void MissingOrAmbiguousProfileNeverGuessesAnotherTarget(int mode,string en,string zh)
    {
        var target=mode==0?RouteTarget.Automatic("gone"):RouteTarget.Fixed("gone","n");
        var missing=new RouteTargetLabelCatalog([Profile("existing","Available",Node("n","Node"))]).Resolve(target);
        var ambiguous=new RouteTargetLabelCatalog([Profile("gone","One",Node("n","Node")),Profile("gone","Other",Node("n","Node"))]).Resolve(target);
        Assert.Equal(RouteLabelState.MissingSubscription,missing.State);Assert.Equal(missing,ambiguous);
        Assert.Equal(en,missing.Label("en"));Assert.Equal(zh,missing.Label("zh-CN"));
    }

    [Theory]
    [InlineData(0,"Lowest latency: Empty (no nodes)","自动测速：Empty（无节点）")]
    [InlineData(1,"Specific node: Empty (no nodes)","固定节点：Empty（无节点）")]
    public void EmptyProfileDoesNotLookUsable(int mode,string en,string zh)
    {
        var c=new RouteTargetLabelCatalog([Profile("id","Empty")]);
        var p=c.Resolve(mode==0?RouteTarget.Automatic("id"):RouteTarget.Fixed("id","n"));
        Assert.Equal(RouteLabelState.EmptySubscription,p.State);
        Assert.Equal(en,p.Label("en"));Assert.Equal(zh,p.Label("zh-CN"));
    }

    [Fact]
    public void MissingAmbiguousOrWrongProfileNodeIsVisibleAsMissing()
    {
        var a=Profile("a","A",Node("duplicate","One"),Node("duplicate","Two"),Node("available","Available"));
        var b=Profile("b","B",Node("other","Other"));
        var c=new RouteTargetLabelCatalog([a,b]);
        foreach(var node in new[]{"duplicate","gone","other"})
        {
            var result=c.Resolve(RouteTarget.Fixed("a",node));
            Assert.Equal(RouteLabelState.MissingNode,result.State);
            Assert.Equal("Specific node: Node missing / A",result.Label("en"));
            Assert.Equal("固定节点：固定节点不可用 / A",result.Label("zh-CN"));
        }
        Assert.Equal(RouteLabelState.Fixed,c.Resolve(RouteTarget.Fixed("b","other")).State);
    }

    [Fact]
    public void DirectBlockAndUnknownAreDistinctAndDoNotNeedCatalog()
    {
        Assert.Equal("Direct",RouteTargetPresentation.Unverified(RouteTarget.Direct()).Label("en"));
        Assert.Equal("Block",RouteTargetPresentation.Unverified(RouteTarget.Block()).Label("en"));
        Assert.Equal("Invalid route target",RouteTargetPresentation.Unverified(new RouteTarget{Kind=(RouteKind)99}).Label("en"));
        Assert.Equal("分流目标无效",RouteTargetPresentation.Unverified(null).Label("zh-CN"));
        Assert.Equal("Specific node: Library unverified",RouteTargetPresentation.Unverified(RouteTarget.Fixed("s","n")).Label("en"));
    }

    private sealed class Queue
    {
        private readonly Queue<Action> _actions=new();
        public int Accepted, Attempts, Runs;
        public bool Deny, Throw;
        public bool Post(Action action)
        {
            Attempts++;
            if(Throw)throw new InvalidOperationException("fixture dispatcher unavailable");
            if(Deny)return false;
            Accepted++;_actions.Enqueue(action);return true;
        }
        public void Drain(){while(_actions.TryDequeue(out var action)){Runs++;action();}}
    }
    private static string Label(RouteTargetPresentation p)=>p.Label(L.Language);
    private static Func<int> Count(WindowsAppRoute route)
    {
        int count=0;route.PropertyChanged+=(_,e)=>{if(e.PropertyName==nameof(WindowsAppRoute.TargetLabel))count++;};
        return ()=>count;
    }

    [Fact]
    public void InitialLoadPublishesOnlyWhenTrustedAndLanguageUsesExistingNotification()
    {
        var q=new Queue();bool ready=false;
        var profile=Profile("id","Profile",Node("n","Node"));
        var profiles=new ObservableCollection<SubscriptionRecord>();
        var route=Rule("tool.exe",RouteTarget.Fixed("id","n"));var count=Count(route);
        var rows=new ObservableCollection<WindowsAppRoute>();
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>ready,q.Post);
        profiles.Add(profile);Assert.Equal(0,q.Accepted);
        rows.Add(route);Assert.Equal(1,q.Accepted);Assert.Equal(0,count());
        q.Drain();Assert.Equal(Label(RouteTargetPresentation.Unverified(route.Target)),route.TargetLabel);
        ready=true;projection.RefreshTrust();q.Drain();
        Assert.Equal(Label(new RouteTargetLabelCatalog(profiles).Resolve(route.Target)),route.TargetLabel);
        int after=count();
        route.RefreshLanguage();Assert.Equal(after+1,count());
        for(int i=0;i<100;i++)projection.RefreshTrust();
        Assert.Equal(2,q.Accepted);
    }

    [Fact]
    public void RealCollectionReplacementChangesCurrentLabelsAndPreservesExactRow()
    {
        var q=new Queue();var p=Profile("s","Old",Node("n","Old node"));
        var profiles=new ObservableCollection<SubscriptionRecord>{p};
        var fixedRoute=Rule("fixed.exe",RouteTarget.Fixed("s","n"));
        var autoRoute=Rule("auto.exe",RouteTarget.Automatic("s"));
        var rows=new ObservableCollection<WindowsAppRoute>{fixedRoute,autoRoute};
        var fixedCount=Count(fixedRoute);var autoCount=Count(autoRoute);
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,q.Post);q.Drain();
        var oldLabel=fixedRoute.TargetLabel;var realIdentity=fixedRoute.Target;
        profiles[0]=Profile("s","Renamed",Node("n","Renamed node"));
        Assert.Equal(oldLabel,fixedRoute.TargetLabel);Assert.Equal(1,fixedCount());
        q.Drain();
        Assert.Contains("Renamed node",fixedRoute.TargetLabel);Assert.Contains("Renamed",autoRoute.TargetLabel);
        Assert.Same(fixedRoute,rows[0]);Assert.Same(realIdentity,fixedRoute.Target);
        Assert.Equal(2,fixedCount());Assert.Equal(2,autoCount());
        profiles[0]=Profile("s","Renamed",Node("n","Renamed node"));q.Drain();
        Assert.Equal(2,fixedCount());Assert.Equal(2,autoCount()); // same semantic presentation, no redraw
        profiles.Clear();q.Drain();
        Assert.Equal(Label(new RouteTargetPresentation(RouteKind.FixedNode,RouteLabelState.MissingSubscription)),fixedRoute.TargetLabel);
        profiles.Add(Profile("s","Restored",Node("n","Restored node")));q.Drain();
        Assert.Contains("Restored node",fixedRoute.TargetLabel);
    }

    [Fact]
    public void BatchRebuildsOnceAndNotifiesOnlyChangedRoutesWithoutPolling()
    {
        var q=new Queue();var profiles=new ObservableCollection<SubscriptionRecord>{Profile("s","Profile",Node("n","Node"))};
        var rows=new ObservableCollection<WindowsAppRoute>();
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,q.Post);
        var counters=new List<Func<int>>();
        for(int i=0;i<512;i++){var route=Rule($"tool{i}.exe",RouteTarget.Fixed("s","n"));counters.Add(Count(route));rows.Add(route);}
        Assert.Equal(1,q.Accepted);Assert.All(counters,c=>Assert.Equal(0,c()));q.Drain();
        Assert.Equal(1,q.Runs);Assert.All(counters,c=>Assert.Equal(1,c()));
        for(int i=0;i<64;i++)profiles[0]=Profile("s","Profile",Node("n",$"Node {i}"));
        Assert.Equal(2,q.Accepted);q.Drain();Assert.All(counters,c=>Assert.Equal(2,c()));
        Assert.All(rows,row=>Assert.Contains("Node 63",row.TargetLabel));
        var newest=Rule("latest.exe",RouteTarget.Fixed("s","n"));var lastCount=Count(newest);
        rows.Add(newest);q.Drain();Assert.Equal(1,lastCount());Assert.All(counters,c=>Assert.Equal(2,c()));
        for(int i=0;i<1000;i++)projection.RefreshTrust();
        Assert.Equal(3,q.Accepted);
    }

    [Fact]
    public void StaleRemovedPendingReferenceNeverReceivesNewProjection()
    {
        var q=new Queue();var profiles=new ObservableCollection<SubscriptionRecord>{Profile("s","P",Node("n","N"))};
        var before=Rule("same.exe",RouteTarget.Fixed("s","n"));var after=Rule("same.exe",RouteTarget.Automatic("s"));
        var oldCount=Count(before);var newCount=Count(after);
        var rows=new ObservableCollection<WindowsAppRoute>();
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,q.Post);
        rows.Add(before);rows[0]=after;
        var dropped=Rule("deleted.exe",RouteTarget.Fixed("s","n"));var droppedCount=Count(dropped);rows.Add(dropped);rows.Remove(dropped);
        q.Drain();Assert.Equal(0,oldCount());Assert.Equal(0,droppedCount());Assert.Equal(1,newCount());
        Assert.Same(after,Assert.Single(rows));Assert.Contains("P",after.TargetLabel);
    }

    [Fact]
    public void SameObjectReplaceBeforeQueuedFlushRetainsPendingRow()
    {
        var q=new Queue();var profiles=new ObservableCollection<SubscriptionRecord>{Profile("s","P",Node("n","N"))};
        var existing=Rule("existing.exe",RouteTarget.Direct());
        var rows=new ObservableCollection<WindowsAppRoute>{existing};
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,q.Post);q.Drain();
        var added=Rule("new.exe",RouteTarget.Fixed("s","n"));var count=Count(added);
        rows.Add(added);rows[1]=added;
        Assert.Equal(2,q.Accepted);q.Drain();
        Assert.Equal(1,count());Assert.Contains("N",added.TargetLabel);
    }

    [Fact]
    public void LibraryHoldDoesNotContinueClaimingCurrentProxyTargetAndDirectStaysDirect()
    {
        var q=new Queue();bool trusted=true;
        var profiles=new ObservableCollection<SubscriptionRecord>{Profile("s","Old profile",Node("n","Old node"))};
        var proxy=Rule("proxy.exe",RouteTarget.Fixed("s","n"));var direct=Rule("direct.exe",RouteTarget.Direct());
        var directCount=Count(direct);var rows=new ObservableCollection<WindowsAppRoute>{proxy,direct};
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>trusted,q.Post);q.Drain();
        Assert.Contains("Old node",proxy.TargetLabel);
        trusted=false;projection.RefreshTrust();q.Drain();
        Assert.Equal(Label(RouteTargetPresentation.Unverified(proxy.Target)),proxy.TargetLabel);
        profiles[0]=Profile("s","New profile",Node("n","New node"));q.Drain();
        Assert.Equal(Label(RouteTargetPresentation.Unverified(proxy.Target)),proxy.TargetLabel);
        trusted=true;projection.RefreshTrust();q.Drain();
        Assert.Contains("New node",proxy.TargetLabel);Assert.Equal(1,directCount());
    }

    [Fact]
    public async Task PresentationCannotTurnAcknowledgedDurableSaveIntoFailureAndCanRecover()
    {
        var q=new Queue(){Throw=true};var profiles=new ObservableCollection<SubscriptionRecord>{Profile("s","P",Node("n","N"))};
        var rows=new ObservableCollection<WindowsAppRoute>();var route=Rule("tool.exe",RouteTarget.Fixed("s","n"));
        int writes=0,warnings=0;var edits=new DurableRouteEdits(rows,_=>{writes++;return Task.CompletedTask;});
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,q.Post,()=>warnings++);
        Assert.True(await edits.SetAsync(route));Assert.Equal(1,writes);Assert.Same(route,Assert.Single(rows));
        Assert.Equal(Label(RouteTargetPresentation.Unverified(route.Target)),route.TargetLabel);
        q.Throw=false;projection.RefreshTrust();
        System.ComponentModel.PropertyChangedEventHandler failing=(_,e)=>{if(e.PropertyName==nameof(WindowsAppRoute.TargetLabel))throw new InvalidOperationException("fixture view binding");};
        route.PropertyChanged+=failing;
        q.Drain();Assert.Equal(1,warnings);Assert.Equal(1,writes);Assert.Contains("N",route.TargetLabel);
        route.PropertyChanged-=failing;var count=Count(route);
        profiles[0]=Profile("s","P",Node("n","N"));q.Drain();
        Assert.Equal(1,count());Assert.Equal(1,writes);Assert.Equal(1,warnings);
    }

    [Fact]
    public void FailedDispatchAndClosedProjectionCannotLeakCallbacks()
    {
        var q=new Queue(){Deny=true};var profiles=new ObservableCollection<SubscriptionRecord>();
        var rows=new ObservableCollection<WindowsAppRoute>{Rule("app.exe",RouteTarget.Direct())};
        var count=Count(rows[0]);
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,q.Post);
        Assert.Equal(1,q.Attempts);Assert.Equal(0,q.Accepted);
        q.Deny=false;projection.RefreshTrust();Assert.Equal(1,q.Accepted);
        projection.Dispose();q.Drain();Assert.Equal(0,count());
        profiles.Add(Profile("s","S"));rows.Add(Rule("new.exe",RouteTarget.Direct()));projection.RefreshTrust();
        Assert.Equal(1,q.Accepted);
    }

    [Fact]
    public void PresentationAndRetryStateNeverEnterSerializedRoute()
    {
        var row=Rule("tool.exe",RouteTarget.Fixed("s","n"));
        var before=JsonSerializer.Serialize(row);
        row.ApplyTargetPresentation(new(RouteKind.FixedNode,RouteLabelState.Fixed,"Name","Node"));
        Assert.Equal(before,JsonSerializer.Serialize(row));
    }
}
