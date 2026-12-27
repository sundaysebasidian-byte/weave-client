namespace Weave.Windows.Core.Tests;

public sealed class ProfileReviewDiffTests
{
    private static SubscriptionRecord Import(string data,string name="Synthetic",string source="https://old.invalid/fixture") {
        using var importer=new SubscriptionImporter();
        return importer.ImportText(name,source,data);
    }
    private static string Node(string name,string server="192.0.2.1",string password="synthetic-old",string extras="") =>
        $"- {{name: '{name}', type: ss, server: {server}, port: 443, cipher: aes-128-gcm, password: '{password}'{extras}}}";
    private static string Provider(params string[] nodes) => "proxies:\n"+string.Join("\n",nodes)+"\n";
    private static ProfileReviewDiff Compare(SubscriptionRecord old,SubscriptionRecord next,CancellationToken token=default)=>
        ProfileReviewDiff.Compare(ProfileReviewInput.Capture(old),ProfileReviewInput.Capture(SubscriptionReconciliation.PreserveNodeIds(old,next)),token);
    private static WindowsAppRoute Rule(string name,RouteTarget target)=>new(){ProcessName=name,DisplayName=name,Target=target};

    [Fact]
    public void ActualImporterSameNameProtocolChangedServerAndPasswordNeedsVisibleModifiedWarning()
    {
        var old=Import(Provider(Node("same")));
        var next=Import(Provider(Node("same","198.51.100.2","synthetic-new")));
        var stable=SubscriptionReconciliation.PreserveNodeIds(old,next);
        Assert.Equal(old.Nodes[0].Id,stable.Nodes[0].Id);
        Assert.False(ProfileRefresh.SameContents(old,stable));
        var diff=Compare(old,next);
        Assert.True(diff.ConfigurationVerified);Assert.Empty(diff.Added);Assert.Empty(diff.Removed);
        Assert.Equal("same",Assert.Single(diff.Modified).Name);
        var routes=new[]{Rule("affected.exe",RouteTarget.Fixed(old.Id,old.Nodes[0].Id)),Rule("auto.exe",RouteTarget.Automatic(old.Id)),
            Rule("other.exe",RouteTarget.Fixed("different",old.Nodes[0].Id))};
        var impact=diff.Impact(routes,old.Id,old.Nodes[0].Id,old.Id,old.Nodes[0].Id);
        Assert.Equal(0,impact.RemovedRules);Assert.Equal(1,impact.ModifiedRules);Assert.Equal(1,impact.AutomaticRules);
        Assert.True(impact.FixedModified);Assert.True(impact.EntryModified);
        var zh=diff.Describe(impact,"zh-CN");
        Assert.Contains("保留节点配置或显示信息有变化: 1",zh);
        Assert.Contains("引用这些保留节点的应用规则: 1",zh);
        Assert.Contains("已选固定出口的配置或显示信息有变化",zh);
        Assert.Contains("已选入口节点的配置或显示信息有变化",zh);
        Assert.Contains("引用已移除节点的应用规则: 0",zh);
        var en=diff.Describe(impact,"en");
        Assert.Contains("Retained nodes with changed configuration or display information: 1",en);
        Assert.Contains("App rules using these retained nodes: 1",en);
        Assert.Contains("App rules referencing removed nodes: 0",en);
        Assert.Contains("The selected fixed exit has changed configuration or display information.",en);
        foreach(var secret in new[]{"192.0.2.1","198.51.100.2","synthetic-old","synthetic-new","https://old.invalid"})
        { Assert.DoesNotContain(secret,zh); Assert.DoesNotContain(secret,en); }
    }

    [Fact]
    public void AddRemoveAndModifiedAreDisjointAndApplicationImpactIsExact()
    {
        var old=Import(Provider(Node("keep"),Node("change"),Node("removed")));
        var next=Import(Provider(Node("keep"),Node("change","198.51.100.2"),Node("added")));
        var diff=Compare(old,next);
        Assert.Equal("added",Assert.Single(diff.Added).Name);
        Assert.Equal("removed",Assert.Single(diff.Removed).Name);
        Assert.Equal("change",Assert.Single(diff.Modified).Name);
        var routes=new[]{Rule("a.exe",RouteTarget.Fixed(old.Id,old.Nodes[1].Id)),Rule("b.exe",RouteTarget.Fixed(old.Id,old.Nodes[2].Id)),
            Rule("c.exe",RouteTarget.Fixed(old.Id,old.Nodes[0].Id))};
        var impacts=diff.Impact(routes,old.Id,old.Nodes[2].Id,old.Id,old.Nodes[1].Id);
        Assert.Equal(1,impacts.RemovedRules);Assert.Equal(1,impacts.ModifiedRules);Assert.True(impacts.FixedRemoved);Assert.True(impacts.EntryModified);
    }

    [Fact]
    public void MappingFieldOrderAloneDoesNotInventChangedRetainedNode()
    {
        var old=Import(Provider(Node("same")));
        var next=Import("proxies:\n- {password: 'synthetic-old', cipher: aes-128-gcm, port: 443, server: 192.0.2.1, type: ss, name: 'same'}\n");
        var diff=Compare(old,next);
        Assert.True(diff.ConfigurationVerified);Assert.Empty(diff.Modified);
        Assert.True(diff.ProviderChanged);
        var impact=diff.Impact([Rule("auto.exe",RouteTarget.Automatic(old.Id))],null,null,null,null);
        Assert.Equal(0,impact.AutomaticRules);
        Assert.Contains("配置文本已变更；可比较的节点字段未发现变化。",diff.Describe(impact,"zh-CN"));
        Assert.DoesNotContain("可能受影响的自动选择规则",diff.Describe(impact,"zh-CN"));
    }

    [Fact]
    public void SequenceOrderWithinRealNormalizedNodeMatters()
    {
        var old=Import("proxies: [{name: 'same', type: trojan, server: example.invalid, port: 443, password: 'fixture', alpn: [h2, http/1.1]}]");
        var next=Import("proxies: [{name: 'same', type: trojan, server: example.invalid, port: 443, password: 'fixture', alpn: [http/1.1, h2]}]");
        Assert.Equal("same",Assert.Single(Compare(old,next).Modified).Name);
    }

    [Fact]
    public void NestedConfigurationChangesMatterWithoutLeakingHeaderValues()
    {
        var old=Import("proxies: [{name: 'same', type: trojan, server: example.invalid, port: 443, password: 'fixture', ws-opts: {path: /old, headers: {X-Private: old-value}}}]");
        var next=Import("proxies: [{name: 'same', type: trojan, server: example.invalid, port: 443, password: 'fixture', ws-opts: {path: /old, headers: {X-Private: new-value}}}]");
        var diff=Compare(old,next);
        Assert.Single(diff.Modified);
        var text=diff.Describe(default,"zh-CN");
        Assert.DoesNotContain("old-value",text);Assert.DoesNotContain("new-value",text);
    }

    [Fact]
    public void RetainedProviderOrderChangeIsSeparateFromNodeModification()
    {
        var old=Import(Provider(Node("one"),Node("two")));
        var next=Import(Provider(Node("two"),Node("one")));
        var diff=Compare(old,next);Assert.True(diff.RetainedOrderChanged);Assert.Empty(diff.Modified);
        Assert.Contains("保留节点的顺序已变更。",diff.Describe(default,"zh-CN"));
    }

    [Fact]
    public void NameAndSourceChangePreserveNodeComparisonWithoutDisplayingSource()
    {
        var payload=Provider(Node("same"));var old=Import(payload);
        var next=Import(payload,"New name","https://new.invalid/secret-token");
        var diff=Compare(old,next);Assert.True(diff.SourceChanged);Assert.True(diff.NameChanged);
        Assert.False(diff.ProviderChanged);Assert.Empty(diff.Modified);Assert.True(diff.ConfigurationVerified);
        var preview=diff.Describe(default,"zh-CN");
        Assert.Contains("订阅来源已变更（不显示链接）。",preview);Assert.Contains("订阅名称已变更。",preview);
        Assert.DoesNotContain("https://new.invalid",preview);Assert.DoesNotContain("secret-token",preview);
    }

    [Fact]
    public void LegacyMalformedProviderIsUnverifiedNotZeroChangedAndDoesNotPreventReview()
    {
        var old=Import(Provider(Node("same")));
        var bad=new SubscriptionRecord{Id=old.Id,Name=old.Name,Source=old.Source,Payload=old.Payload,ProviderYaml="not a valid mapping",Nodes=old.Nodes};
        var next=Import(Provider(Node("same","198.51.100.2")));
        var diff=Compare(bad,next);Assert.True(diff.IdentityVerified);Assert.False(diff.ConfigurationVerified);
        var preview=diff.Describe(default,"zh-CN");
        Assert.Contains("修改数量及相关规则影响未确认",preview);
        Assert.DoesNotContain("保留节点配置或显示信息有变化: 0",preview);
    }

    [Fact]
    public void MetadataProviderMismatchIsUnverifiedNotAnArbitraryNameAssociation()
    {
        var old=Import(Provider(Node("same")));
        var bad=new SubscriptionRecord{Id=old.Id,Name=old.Name,Source=old.Source,Payload=old.Payload,ProviderYaml=Provider(Node("other")),Nodes=old.Nodes};
        var diff=Compare(bad,Import(Provider(Node("same","198.51.100.2"))));
        Assert.True(diff.IdentityVerified);Assert.False(diff.ConfigurationVerified);
    }

    [Fact]
    public void DuplicateDurableIdsReturnExplicitUnknown()
    {
        var old=Import(Provider(Node("a"),Node("b")));
        var broken=new SubscriptionRecord{Id=old.Id,Name=old.Name,Source=old.Source,Payload=old.Payload,ProviderYaml=old.ProviderYaml,
            Nodes=[old.Nodes[0],new(){Id=old.Nodes[0].Id,Name="b",RawName="b",Protocol="ss"}]};
        var diff=Compare(broken,Import(Provider(Node("a"),Node("b"))));
        Assert.False(diff.IdentityVerified);Assert.False(diff.ConfigurationVerified);
        Assert.Contains("增删及规则影响未确认",diff.Describe(default,"zh-CN"));
    }

    [Fact]
    public void ActualInputSnapshotDetectsRenameOrNodeReorderBeforeReview()
    {
        var record=Import(Provider(Node("one"),Node("two")));
        var input=ProfileReviewInput.Capture(record);Assert.True(input.Matches(record));
        record.Name="renamed";Assert.False(input.Matches(record));record.Name=input.Name;
        record.Nodes.Reverse();Assert.False(input.Matches(record));
    }

    [Fact]
    public void CanceledComparisonDoesNotBuildReview()
    {
        var old=Import(Provider(Node("same")));using var cts=new CancellationTokenSource();cts.Cancel();
        Assert.ThrowsAny<OperationCanceledException>(()=>Compare(old,old,cts.Token));
    }

    [Fact]
    public void ModifiedNameListIsBoundedButCountAndRouteImpactCoverAll()
    {
        var names=Enumerable.Range(0,45).Select(i=>$"fixture-{i:00}").ToArray();
        var old=Import(Provider(names.Select(n=>Node(n)).ToArray()));
        var next=Import(Provider(names.Select(n=>Node(n,"198.51.100.2")).ToArray()));
        var diff=Compare(old,next);Assert.Equal(45,diff.Modified.Length);
        var impact=diff.Impact([Rule("last.exe",RouteTarget.Fixed(old.Id,old.Nodes[^1].Id))],null,null,null,null);
        Assert.Equal(1,impact.ModifiedRules);
        var preview=diff.Describe(impact,"zh-CN");
        Assert.Contains("保留节点配置或显示信息有变化: 45",preview);
        Assert.Contains("~ fixture-39",preview);
        Assert.DoesNotContain("~ fixture-40",preview);
        Assert.DoesNotContain("~ fixture-44",preview);
    }

    [Fact]
    public void ScalarStyleChangeIsConservativelyReviewed()
    {
        var old=Import("proxies: [{name: 'same', type: http, server: example.invalid, port: 443}]");
        var next=Import("proxies: [{name: 'same', type: http, server: example.invalid, port: '443'}]");
        Assert.NotEqual(old.ProviderYaml,next.ProviderYaml);
        var diff=Compare(old,next);
        Assert.True(diff.ConfigurationVerified);Assert.Single(diff.Modified);
    }

    [Fact]
    public void ActualBoundedParserCanReviewTwoThousandNodesWithoutBorrowedIds()
    {
        var names=Enumerable.Range(0,2000).Select(i=>$"node-{i:0000}").ToArray();
        var old=Import(Provider(names.Select(n=>Node(n)).ToArray()));
        var next=Import(Provider(names.Select(n=>n=="node-1739"?Node(n,"198.51.100.2"):Node(n)).ToArray()));
        var diff=Compare(old,next);
        Assert.Equal(2000,diff.BeforeCount);Assert.Equal(2000,diff.AfterCount);
        Assert.Empty(diff.Added);Assert.Empty(diff.Removed);
        Assert.Equal("node-1739",Assert.Single(diff.Modified).Name);
    }
}
