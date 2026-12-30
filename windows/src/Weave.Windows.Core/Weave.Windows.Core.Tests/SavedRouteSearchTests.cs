using System.Collections.ObjectModel;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class SavedRouteSearchTests
{
    private static WindowsAppRoute Row(string process, RouteTarget target, string display = "hidden-name")
        => new() { ProcessName=process, DisplayName=display, Target=target };
    private static ProxyNode Node(string id,string name)=>new(){Id=id,Name=name,RawName=name,Protocol="http"};
    private static SubscriptionRecord Profile(string id,string name,params ProxyNode[] nodes)=>new()
    {
        Id=id, Name=name, Nodes=nodes.ToList(), Source="https://private.invalid/synthetic-secret",
        Payload="hidden-payload",ProviderYaml="hidden-provider",
    };

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData(" ")]
    [InlineData("\t\n")]
    public void BlankQueryPreservesOriginalOrderedReferences(string? query)
    {
        var a=Row("z.exe",RouteTarget.Direct());
        var b=Row("a.exe",RouteTarget.Block());
        var c=Row("B.exe",RouteTarget.Automatic("hidden-target-id"));
        var rows=new[] {a,b,c};
        var filtered=SavedRouteSearch.Filter(rows,query);
        Assert.Equal(3,filtered.Length);
        Assert.Same(a,filtered[0]);Assert.Same(b,filtered[1]);Assert.Same(c,filtered[2]);
        Assert.All(rows,row=>Assert.True(SavedRouteSearch.CanAct(row,rows,query)));
    }

    [Theory]
    [InlineData("chrome",2)]
    [InlineData("CHROME",2)]
    [InlineData("  Chrome.exe  ",1)]
    [InlineData(".exe",3)]
    [InlineData("unknown",0)]
    [InlineData("hidden-name",0)]
    [InlineData("hidden-target-id",0)]
    public void SearchMatchesVisibleProcessNotHiddenMetadata(string query,int expected)
    {
        var rows=new[]{Row("chrome-helper.exe",RouteTarget.Direct()),Row("chrome.exe",RouteTarget.Automatic("hidden-target-id")),Row("editor.exe",RouteTarget.Block())};
        var before=JsonSerializer.Serialize(rows);
        var filtered=SavedRouteSearch.Filter(rows,query);
        Assert.Equal(expected,filtered.Length);
        Assert.True(filtered.SequenceEqual(rows.Where(row=>row.ProcessName.Contains(query.Trim(),StringComparison.OrdinalIgnoreCase)),ReferenceEqualityComparer.Instance));
        Assert.Equal(before,JsonSerializer.Serialize(rows));
    }

    [Theory]
    [InlineData("Tokyo",1)]
    [InlineData("TOKYO",1)]
    [InlineData("日本",1)]
    [InlineData("Same",2)]
    [InlineData("hidden-payload",0)]
    [InlineData("hidden-provider",0)]
    [InlineData("synthetic-secret",0)]
    [InlineData("private.invalid",0)]
    public void SearchResolvedLabelsWithoutInspectingProviderSecrets(string query,int expected)
    {
        var p=Profile("p1","Same",Node("n1","日本 Tokyo"));
        var q=Profile("p2","Same",Node("n2","Other"));
        var a=Row("one.exe",RouteTarget.Fixed("p1","n1"));
        var b=Row("two.exe",RouteTarget.Automatic("p2"));
        var c=Row("three.exe",RouteTarget.Block());
        var catalog=new RouteTargetLabelCatalog([p,q]);
        foreach(var route in new[]{a,b,c})route.ApplyTargetPresentation(catalog.Resolve(route.Target));
        var result=SavedRouteSearch.Filter([a,b,c],query);
        Assert.Equal(expected,result.Length);
        Assert.True(result.All(row=>row==a||row==b));
        if(expected==1)Assert.Same(a,Assert.Single(result));
    }

    [Fact]
    public void LocalizedCurrentDisplayedTargetsAndMissingLabelsAreSearchable()
    {
        var direct=Row("app1.exe",RouteTarget.Direct());
        var block=Row("app2.exe",RouteTarget.Block());
        var missing=Row("app3.exe",RouteTarget.Fixed("missing-id","node"));
        missing.ApplyTargetPresentation(new(RouteKind.FixedNode,RouteLabelState.MissingSubscription));
        var rows=new[]{direct,block,missing};
        Assert.Same(direct,Assert.Single(SavedRouteSearch.Filter(rows,L.T("直连"))));
        Assert.Same(block,Assert.Single(SavedRouteSearch.Filter(rows,L.T("阻止"))));
        Assert.Same(missing,Assert.Single(SavedRouteSearch.Filter(rows,L.T("订阅不可用"))));
        Assert.Empty(SavedRouteSearch.Filter(rows,"missing-id"));
    }

    [Fact]
    public void FilterPreservesExactIdentityAfterAddReplaceRemoveAndSemanticLabelChanges()
    {
        var old=Row("tool.exe",RouteTarget.Fixed("id","n"));
        var other=Row("other.exe",RouteTarget.Direct());
        old.ApplyTargetPresentation(new(RouteKind.FixedNode,RouteLabelState.Fixed,"P","Old node"));
        var rows=new ObservableCollection<WindowsAppRoute>{old,other};
        Assert.Same(old,Assert.Single(SavedRouteSearch.Filter(rows,"Old node")));
        Assert.True(SavedRouteSearch.CanAct(old,rows,"Old node"));
        old.ApplyTargetPresentation(new(RouteKind.FixedNode,RouteLabelState.Fixed,"P","New node"));
        Assert.Empty(SavedRouteSearch.Filter(rows,"Old node"));
        Assert.False(SavedRouteSearch.CanAct(old,rows,"Old node"));
        Assert.Same(old,Assert.Single(SavedRouteSearch.Filter(rows,"New node")));
        var replacement=Row("TOOL.exe",RouteTarget.Block());rows[0]=replacement;
        Assert.False(SavedRouteSearch.CanAct(old,rows,"tool"));
        Assert.True(SavedRouteSearch.CanAct(replacement,rows,"tool"));
        Assert.Same(replacement,Assert.Single(SavedRouteSearch.Filter(rows,"tool")));
        rows.Remove(replacement);
        Assert.False(SavedRouteSearch.CanAct(replacement,rows,"tool"));Assert.Empty(SavedRouteSearch.Filter(rows,"tool"));
        rows.Insert(0,old);Assert.Same(old,Assert.Single(SavedRouteSearch.Filter(rows,"tool")));
        Assert.Same(other,rows[1]);
    }

    [Fact]
    public void AmbiguousOrRetiredRowsCannotActButInvalidLegacyNameRemainsVisible()
    {
        var a=Row("one.exe",RouteTarget.Direct());
        var b=Row("ONE.EXE",RouteTarget.Block());
        Assert.False(SavedRouteSearch.CanAct(a,[a,b],"one"));
        Assert.False(SavedRouteSearch.CanAct(b,[a,b],"one"));
        Assert.True(SavedRouteSearch.CanDelete(a,[a,b],"one"));
        Assert.True(SavedRouteSearch.CanDelete(b,[a,b],"one"));
        Assert.False(SavedRouteSearch.CanDelete(a,[b],"one"));
        Assert.False(SavedRouteSearch.CanDelete(a,[a,a],"one"));
        Assert.False(SavedRouteSearch.CanAct(a,[b],"one"));
        var invalid=Row("",RouteTarget.Direct());
        Assert.True(SavedRouteSearch.CanAct(invalid,[invalid],""));
        var nullProcess=Row(null!,RouteTarget.Direct());
        Assert.Empty(SavedRouteSearch.Filter([nullProcess],"missing"));
        Assert.False(SavedRouteSearch.CanAct(nullProcess,[nullProcess],""));
        Assert.True(SavedRouteSearch.CanDelete(nullProcess,[nullProcess],""));
        Assert.False(SavedRouteSearch.CanDelete(nullProcess,[nullProcess],"missing"));
        Assert.False(SavedRouteSearch.CanDelete(nullProcess,[nullProcess,nullProcess],""));
        Assert.False(SavedRouteSearch.CanDelete(nullProcess,[],""));
    }

    [Fact]
    public void LabelCommitCallbackCoalescesAcrossHundredsOfActualRowsAndNoTrustPolling()
    {
        var work=new Queue<Action>();int posted=0,published=0;
        var profiles=new ObservableCollection<SubscriptionRecord>{Profile("id","Profile",Node("n","Old node"))};
        var rows=new ObservableCollection<WindowsAppRoute>();
        WindowsAppRoute[] observed=[];
        bool trusted=true;
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>trusted,
            action=>{posted++;work.Enqueue(action);return true;},
            presentationCommitted:()=>{published++;observed=SavedRouteSearch.Filter(rows,"New node");});
        for(int i=0;i<512;i++)rows.Add(Row($"tool{i}.exe",RouteTarget.Fixed("id","n")));
        Assert.Equal(1,posted);Assert.Equal(0,published);
        Drain(work);Assert.Equal(1,published);Assert.Empty(observed);
        for(int i=0;i<64;i++)profiles[0]=Profile("id","Profile",Node("n",$"New node {i}"));
        Assert.Equal(2,posted);
        Drain(work);Assert.Equal(2,published);Assert.Equal(512,observed.Length);
        Assert.True(observed.SequenceEqual(rows,ReferenceEqualityComparer.Instance));
        for(int i=0;i<1000;i++)projection.RefreshTrust();
        Assert.Equal(2,posted);Assert.Equal(2,published);
        trusted=false;projection.RefreshTrust();Drain(work);
        Assert.Equal(3,published);Assert.Empty(observed);
        trusted=true;projection.RefreshTrust();Drain(work);
        Assert.Equal(4,published);Assert.Equal(512,observed.Length);
        profiles.Clear();projection.Dispose();Drain(work);Assert.Equal(4,published);
    }

    [Fact]
    public void ReentrantDisposalDuringActualLabelNotificationRetiresNewViewCallback()
    {
        var work=new Queue<Action>();int published=0;
        var profile=Profile("id","P",Node("n","N"));
        var routes=new ObservableCollection<WindowsAppRoute>{Row("one.exe",RouteTarget.Fixed("id","n"))};
        var profiles=new ObservableCollection<SubscriptionRecord>{profile};
        using var projection=new RouteTargetLabelProjection(profiles,routes,()=>true,
            action=>{work.Enqueue(action);return true;},presentationCommitted:()=>published++);
        routes[0].PropertyChanged+=(sender,args)=>projection.Dispose();
        Drain(work);
        Assert.Equal(0,published);
        profiles[0]=Profile("id","New",Node("n","Changed"));
        Drain(work);
        Assert.Equal(0,published);
    }

    [Fact]
    public async Task PresentationCallbackFailureDoesNotTurnAcknowledgedRouteEditIntoFailure()
    {
        var work=new Queue<Action>();int writes=0,warnings=0;
        var profiles=new ObservableCollection<SubscriptionRecord>();
        var rows=new ObservableCollection<WindowsAppRoute>();
        var route=Row("fixture.exe",RouteTarget.Direct());
        var edits=new DurableRouteEdits(rows,_=>{writes++;return Task.CompletedTask;});
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,
            action=>{work.Enqueue(action);return true;},()=>warnings++,
            ()=>throw new InvalidOperationException("synthetic presentation failure"));
        Assert.True(await edits.SetAsync(route));Assert.Equal(1,writes);Assert.Equal(0,warnings);
        Drain(work);Assert.Equal(1,warnings);Assert.Equal(1,writes);Assert.Same(route,Assert.Single(rows));
        Assert.True(SavedRouteSearch.CanAct(route,rows,"fixture"));
    }

    [Fact]
    public async Task ExactDeletionRecoversSelectedLegacyDuplicateWithoutDeletingFirstNameMatch()
    {
        var first=Row("same.exe",RouteTarget.Direct());
        var selected=Row("SAME.EXE",RouteTarget.Block());
        var rows=new ObservableCollection<WindowsAppRoute>{first,selected};
        int writes=0;
        var edits=new DurableRouteEdits(rows,next=>{writes++;Assert.Same(first,Assert.Single(next));return Task.CompletedTask;});
        Assert.True(await edits.RemoveExactAsync(selected));
        Assert.Equal(1,writes);Assert.Same(first,Assert.Single(rows));
        Assert.False(await edits.RemoveExactAsync(selected));Assert.Equal(1,writes);
        Assert.Same(first,Assert.Single(rows));
    }

    [Fact]
    public async Task ExactDeletionWaitingBehindReplacementCannotDeleteNewSameNameRow()
    {
        var original=Row("same.exe",RouteTarget.Direct());
        var replacement=Row("SAME.EXE",RouteTarget.Block());
        var rows=new ObservableCollection<WindowsAppRoute>{original};
        var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int writes=0;
        var edits=new DurableRouteEdits(rows,async next=>{writes++;Assert.Same(replacement,Assert.Single(next));entered.TrySetResult();await release.Task;});
        var replacing=edits.SetAsync(replacement);
        await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        var deleting=edits.RemoveExactAsync(original);
        Assert.False(deleting.IsCompleted);
        release.TrySetResult();
        Assert.True(await replacing);Assert.False(await deleting);
        Assert.Equal(1,writes);Assert.Same(replacement,Assert.Single(rows));
    }

    [Fact]
    public async Task ExactDeletionRefusesRepeatedSameObjectWithoutWriting()
    {
        var repeated=Row("same.exe",RouteTarget.Direct());
        var rows=new ObservableCollection<WindowsAppRoute>{repeated,repeated};
        var edits=new DurableRouteEdits(rows,_=>throw new InvalidOperationException("unexpected write"));
        Assert.False(await edits.RemoveExactAsync(repeated));
        Assert.Equal(2,rows.Count);
    }

    private static void Drain(Queue<Action> work)
    {while(work.TryDequeue(out var a))a();}
}
