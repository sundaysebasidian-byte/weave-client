using System.Text.Json.Nodes;

namespace Weave.Windows.Core.Tests;

public sealed class NamedExitBackupTests
{
    private static readonly SubscriptionImporter Importer=new();
    private static readonly BackupContent Empty=new([], "", "", [], []);
    private static readonly string A="00000000-0000-0000-0000-000000000011", B="00000000-0000-0000-0000-000000000012";
    private static SubscriptionRecord Profile(string name,string server)=>Importer.ImportText(name,AnonymousClipboardImport.ManualSource, $$"""
        proxies:
          - {name: same, type: trojan, server: {{server}}, port: 443, password: synthetic}
        """);
    private static (BackupContent content,NamedExitGroup leaf,NamedExitGroup parent) Source()
    {
        var a=Profile("A","a.example.com");var b=Profile("B","b.example.com");
        Assert.NotEqual(a.Id,b.Id); // actual named clipboard identity is source + name
        var left=NamedExitMember.Node(a.Id,a.Nodes[0].Id);var right=NamedExitMember.Node(b.Id,b.Nodes[0].Id);
        var leaf=new NamedExitGroup(A,"Across providers",NamedExitStrategy.Select,[left,right],right);
        var parent=new NamedExitGroup(B,"Parent",NamedExitStrategy.Failover,[NamedExitMember.Group(A)]);
        return (new BackupContent([a,b],"","",[new("ai","","",RouteTarget.NamedGroup(B))],
            [new() { ProcessName="synthetic.exe", DisplayName="Synthetic",Target=RouteTarget.NamedGroup(A) }])
            { Groups=[parent,leaf] },leaf,parent);
    }

    [Fact]
    public void ExactEncryptedCrossSubscriptionManualAndNestedMembershipRestoredBeforeTargets()
    {
        var (content,leaf,parent)=Source();
        var entries=BackupDocument.Write(content,RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13");
        var publicRows=JsonNode.Parse(entries["custom-groups.json"])!.AsArray();
        Assert.Equal("FAILOVER",(string?)publicRows[0]!["strategy"]);
        Assert.Equal(A,(string?)publicRows[0]!["childGroups"]![0]);
        Assert.Equal("SELECT",(string?)publicRows[1]!["strategy"]);
        Assert.Equal(2,publicRows[1]!["members"]!.AsArray().Count);
        Assert.Equal((string?)publicRows[1]!["members"]![1]!["s"],(string?)publicRows[1]!["windowsSelection"]!["s"]);
        var encrypted=BackupFile.Encrypt(entries,"synthetic-passphrase");
        var restored=BackupDocument.ReadAdditions(BackupFile.Decrypt(encrypted,"synthetic-passphrase"),Empty,Importer,default);
        Assert.Equal(0,restored.Skipped);Assert.Equal(2,restored.Groups.Count);
        var newLeaf=restored.Groups.Single(g=>g.Id==A);
        Assert.Equal(newLeaf.Members[1],newLeaf.Selection);
        Assert.NotEqual(newLeaf.Members[0].SubscriptionId,newLeaf.Members[1].SubscriptionId);
        // RouteTarget is a mutable-reference class, not a value record.
        // Compare every persisted field and independently decode the exact
        // UUID, so an accidental cross-group retarget always fails.
        void ExactTarget(RouteTarget actual,string expectedId)
        {
            Assert.Equal(RouteKind.NamedGroup,actual.Kind);
            Assert.Equal(NamedExitGroupGraph.SelectionPrefix+expectedId,actual.SubscriptionId);
            Assert.Null(actual.NodeId);Assert.Null(actual.Words);
            Assert.Equal(expectedId,NamedExitGroupGraph.RouteGroup(actual));
        }
        ExactTarget(Assert.Single(restored.Services).Target,B);
        ExactTarget(Assert.Single(restored.Apps).Target,A);
        var current=new BackupContent(restored.Subscriptions,"","",restored.Services,restored.Apps){Groups=restored.Groups};
        Assert.True(BackupDocument.ReadAdditions(entries,current,Importer,default).IsEmpty);
    }

    [Fact]
    public void AndroidManualWithoutStableSelectionAndDependentTargetsAreSkippedNotWidened()
    {
        var (content,_,_)=Source();var entries=BackupDocument.Write(content,RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13");
        var rows=JsonNode.Parse(entries["custom-groups.json"])!.AsArray();
        rows[1]!.AsObject().Remove("windowsSelection");entries["custom-groups.json"]=rows.ToJsonString();
        var restored=BackupDocument.ReadAdditions(entries,Empty,Importer,default);
        Assert.Empty(restored.Groups);Assert.Empty(restored.Apps);Assert.Empty(restored.Services);
        Assert.Equal(4,restored.Skipped);
    }

    [Fact]
    public void UnsupportedAndroidHopOrIdConflictNeverRetargetsSavedRule()
    {
        var (content,leaf,parent)=Source();var entries=BackupDocument.Write(content,RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13");
        var rows=JsonNode.Parse(entries["custom-groups.json"])!.AsArray();
        rows[1]!["entry"]=rows[1]!["members"]![0]!.DeepClone();entries["custom-groups.json"]=rows.ToJsonString();
        var restored=BackupDocument.ReadAdditions(entries,Empty,Importer,default);
        Assert.Empty(restored.Groups);Assert.Empty(restored.Services);Assert.Equal(4,restored.Skipped);
        entries=BackupDocument.Write(content,RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13");
        var held=new BackupContent(content.Subscriptions,"","",[],[]){Groups=[leaf with {Name="different prior group"},parent]};
        restored=BackupDocument.ReadAdditions(entries,held,Importer,default);
        Assert.Empty(restored.Groups);Assert.Empty(restored.Services);Assert.Empty(restored.Apps);
    }

    [Fact]
    public void AmbiguousPublicSubscriptionIdentityNeverRetargetsNamedOrDependentRules()
    {
        var (content,_,_)=Source();
        var entries=BackupDocument.Write(content,RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13");
        var sources=JsonNode.Parse(entries["subscriptions.json"])!.AsArray();
        Assert.Equal(2,sources.Count);
        sources[1]!["id"]=(string?)sources[0]!["id"];
        entries["subscriptions.json"]=sources.ToJsonString();
        var restored=BackupDocument.ReadAdditions(entries,Empty,Importer,default);
        Assert.Empty(restored.Groups);Assert.Empty(restored.Services);Assert.Empty(restored.Apps);
        Assert.Equal(4,restored.Skipped);
        Assert.Throws<InvalidDataException>(()=>BackupDocument.Write(content with
            {Subscriptions=[content.Subscriptions[0],content.Subscriptions[0]]},RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13"));
    }

    [Fact]
    public void StaleOrUnverifiedCatalogCannotSilentlyDisappearFromBackup()
    {
        var(content,_,_)=Source();
        Assert.Throws<InvalidDataException>(()=>BackupDocument.Write(content with {GroupsVerified=false},RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13"));
        Assert.Throws<InvalidDataException>(()=>BackupDocument.Write(content with {Subscriptions=[]},RoutingMode.Rule,DateTimeOffset.UnixEpoch,"0.5.13"));
    }
}
