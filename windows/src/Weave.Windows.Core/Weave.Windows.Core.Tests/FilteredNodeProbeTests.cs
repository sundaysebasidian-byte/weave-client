using System.Collections.Concurrent;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class FilteredNodeProbeTests
{
    private static ProxyNode Node(int i, string? raw = null, string? id = null) => new()
        { Id = id ?? $"id-{i}", RawName = raw ?? $"raw-{i}", Name = i is 3 or 7 ? $"HK Needle {i}" : $"US Other {i}", Protocol = "vless", Index = i };
    private static SubscriptionRecord Profile(params ProxyNode[] nodes) => new()
        { Id = "fixture", Name = "Fixture", Source = "inline://fake", Payload = "synthetic", ProviderYaml = "synthetic", Nodes = nodes.ToList() };
    private static NodeProbePlan? Plan(SubscriptionRecord p, bool filtered, IEnumerable<ProxyNode?>? rows,
        out NodeProbePlanFailure failure, string region = "HK", string query = "Needle")
        => NodeProbePlan.Create(p, filtered, rows, region, query, out failure);

    [Fact]
    public async Task ActualThreeRoundSchedulerTouchesOnlyFrozenMatchingCohort()
    {
        var p = Profile(Enumerable.Range(0, 100).Select(i=>Node(i)).ToArray());
        var shown = new List<ProxyNode> { p.Nodes[7], p.Nodes[3] }; // ranked display order differs from catalog
        var plan = Plan(p, true, shown, out var failure);
        Assert.NotNull(plan); Assert.Equal(NodeProbePlanFailure.None, failure);
        Assert.Equal(100, plan.CatalogCount); Assert.True(plan.Filtered);
        Assert.Equal([p.Nodes[3],p.Nodes[7]],plan.Nodes);
        shown.Clear(); shown.Add(p.Nodes[1]); // a filter/list edit during the run cannot retarget
        var actual = new ConcurrentBag<string>();
        var byName = plan.Nodes.ToDictionary(n => MihomoConfigBuilder.NodePrefix(p.Id)+n.RawName);
        var history = new NodeHistory();
        for(int round=0;round<NodeQualityMatrix.RoundsPerNode;round++)
        {
            var result = await ConnectionSampling.ProbeNodesAsync(byName.Keys,
                (name,_)=>{actual.Add(name);return Task.FromResult<int?>(name.EndsWith("3",StringComparison.Ordinal)?48:null);},
                CancellationToken.None,3);
            foreach(var (name,delay) in result) history.Record(byName[name].Id,delay);
        }
        Assert.Equal(6,actual.Count);
        Assert.All(byName.Keys,name=>Assert.Equal(3,actual.Count(n=>n==name)));
        Assert.False(history.Latest(p.Nodes[1].Id).Tested);
        Assert.Equal((true,(int?)48),history.Latest(p.Nodes[3].Id));
        Assert.Equal((true,(int?)null),history.Latest(p.Nodes[7].Id));
        Assert.Equal(new SubscriptionHealthCoverage(100,2,1),SubscriptionHealth.MeasureCoverage(p.Nodes,history));
    }

    [Fact]
    public void AllActionIgnoresActiveFilterWithoutChangingCatalogOrder()
    {
        var p = Profile(Node(2),Node(3),Node(7),Node(1));
        var plan = Plan(p,false,[p.Nodes[1]],out var failure);
        Assert.NotNull(plan);Assert.Equal(NodeProbePlanFailure.None,failure);
        Assert.False(plan.Filtered);Assert.Equal(p.Nodes,plan.Nodes);
    }

    [Theory]
    [InlineData("null-rows",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("stale-object",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("duplicate-row",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("foreign-row",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("missing-match",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("extra-in-catalog",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("empty-but-matches",nameof(NodeProbePlanFailure.StaleSelection))]
    [InlineData("empty-true",nameof(NodeProbePlanFailure.Empty))]
    [InlineData("no-catalog",nameof(NodeProbePlanFailure.Empty))]
    [InlineData("outside-filter-duplicate-id",nameof(NodeProbePlanFailure.InvalidCatalog))]
    [InlineData("outside-filter-duplicate-name",nameof(NodeProbePlanFailure.InvalidCatalog))]
    [InlineData("outside-filter-empty-id",nameof(NodeProbePlanFailure.InvalidCatalog))]
    [InlineData("outside-filter-empty-name",nameof(NodeProbePlanFailure.InvalidCatalog))]
    public void CannotAccidentallyExpandOrProbeAnAmbiguousHiddenCatalog(string scenario,string expected)
    {
        var a=Node(3);var b=Node(7);var other=Node(1);
        var p=Profile(a,b,other);
        IEnumerable<ProxyNode?>? visible=new[]{a,b};
        string query="Needle";
        switch(scenario)
        {
            case "null-rows": visible=null;break;
            case "stale-object":visible=[Node(3),b];break;
            case "duplicate-row":visible=[a,b,a];break;
            case "foreign-row":visible=[a,b,Node(22)];break;
            case "missing-match":visible=[a];break;
            case "extra-in-catalog":visible=[a,b,other];break;
            case "empty-but-matches":visible=[];break;
            case "empty-true":visible=[];query="not-found";break;
            case "no-catalog":p.Nodes.Clear();visible=[];break;
            case "outside-filter-duplicate-id":p.Nodes.Add(Node(8,id:other.Id));break;
            case "outside-filter-duplicate-name":p.Nodes.Add(Node(8,raw:other.RawName));break;
            case "outside-filter-empty-id":p.Nodes.Add(Node(8,id:""));break;
            case "outside-filter-empty-name":p.Nodes.Add(Node(8,raw:""));break;
        }
        Assert.Null(Plan(p,true,visible,out var failure,query:query));Assert.Equal(expected,failure.ToString());
    }

    [Theory]
    [InlineData(0,0,null)]
    [InlineData(1,1,null)]
    [InlineData(1,0,null)]
    [InlineData(99,99,null)]
    [InlineData(100,0,0d)]
    [InlineData(100,75,.75)]
    [InlineData(100,100,1d)]
    public void RingColorRequiresFullCoverageWithoutCallingUntestedFailures(int tested,int responded,double? fraction)
    {
        var p=Profile(Enumerable.Range(0,100).Select(i=>Node(i)).ToArray());
        var history=new NodeHistory();
        for(int i=0;i<tested;i++)history.Record(p.Nodes[i].Id,i<responded?40:null);
        var coverage=SubscriptionHealth.MeasureCoverage(p.Nodes,history);
        Assert.Equal(new SubscriptionHealthCoverage(100,tested,responded),coverage);
        p.SetHealthCoverage(coverage);
        if(fraction is double complete)Assert.Equal(complete,p.Health);else Assert.True(double.IsNaN(p.Health));
        Assert.Equal(tested==0?(double?)null:(double)responded/tested,SubscriptionHealth.Fraction(p.Nodes,history)); // legacy statistical API unchanged
        Assert.Contains($"{tested}/100",coverage.ShortText("en"));Assert.Contains($"{tested}/100",coverage.ShortText("zh-CN"));
        Assert.Contains("not failures",coverage.Describe("en"));Assert.Contains("不是实时",coverage.Describe("zh-CN"));
    }

    [Fact]
    public void DuplicateTestedIdentityAndRemovedRecordsCannotFakeFullCoverage()
    {
        var a=Node(3);var p=Profile(a,Node(7,id:a.Id),Node(8,id:a.Id),Node(9));
        var history=new NodeHistory();history.Record(a.Id,50);history.Record(p.Nodes[3].Id,null);history.Record("removed",35);
        Assert.Equal(new SubscriptionHealthCoverage(4,1,0),SubscriptionHealth.MeasureCoverage(p.Nodes,history));
        Assert.Null(SubscriptionHealth.MeasureCoverage(p.Nodes,history).CompleteFraction);
        history.Clear();Assert.Equal(new SubscriptionHealthCoverage(4,0,0),SubscriptionHealth.MeasureCoverage(p.Nodes,history));
        Assert.Equal(new SubscriptionHealthCoverage(0,0,0),SubscriptionHealth.MeasureCoverage([],history));
        Assert.Null(SubscriptionHealth.MeasureCoverage([],history).CompleteFraction);
    }

    [Fact]
    public void CoverageNotificationsAndSerializationRemainTransient()
    {
        var p=Profile(Node(3),Node(7));var changes=new List<string?>();
        p.PropertyChanged+=(_,e)=>changes.Add(e.PropertyName);
        p.SetHealthCoverage(new(2,1,1));
        Assert.Contains(nameof(p.HealthCoverageText),changes);Assert.Contains(nameof(p.HealthCoverageHelp),changes);
        changes.Clear();p.SetHealthCoverage(new(2,1,1));Assert.Empty(changes);
        p.RefreshLanguage();Assert.Contains(nameof(p.HealthCoverageText),changes);Assert.Contains(nameof(p.HealthCoverageHelp),changes);
        var json=JsonSerializer.Serialize(p);
        Assert.DoesNotContain("HealthCoverage",json);Assert.DoesNotContain("\"Health\"",json);
        p.SetHealthCoverage(new(2,2,1));Assert.Equal(.5,p.Health);
    }

    [Fact]
    public void FilteredRankKeepsOriginalScopeAndDoesNotClaimWholeSubscription()
    {
        var p=Profile(Node(3),Node(7),Node(9));
        var plan=Plan(p,true,[p.Nodes[0],p.Nodes[1]],out _);
        Assert.NotNull(plan);
        var rows=plan.Nodes.Select(n=>NodeQualityMatrix.Summarize(new(n.RawName,n.Name,n.Protocol,[10,null,30]))).ToArray();
        var snapshot=new NodeQualityReportSnapshot(new(32123,false,new Dictionary<string,int>()),p,4,DateTimeOffset.UnixEpoch,rows,plan);
        Assert.True(snapshot.Filtered);Assert.Equal(3,snapshot.CatalogCount);
        Assert.Contains("2 / 3",snapshot.Describe("en"));Assert.Contains("does not represent the whole subscription",snapshot.Describe("en"));
        Assert.Contains("不代表整个订阅",snapshot.Describe("zh-CN"));
        Assert.Throws<ArgumentException>(()=>new NodeQualityReportSnapshot(snapshot.Endpoint,p,4,snapshot.CompletedAt,[],plan));
    }
}
