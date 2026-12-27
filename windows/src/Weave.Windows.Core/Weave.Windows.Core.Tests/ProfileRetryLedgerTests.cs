using System.Text.Json;
namespace Weave.Windows.Core.Tests;

public sealed class ProfileRetryLedgerTests
{
    internal static SubscriptionRecord Record(string id, string configuration="one", bool remote=true, DateTimeOffset? updated=null)=>
        new() {Id=id,Name="QA "+id,Source=remote?"https://"+id+".invalid/sub":"file:///fixture",Payload=configuration,
            ProviderYaml=configuration,UpdatedAt=updated??DateTimeOffset.Parse("2026-12-27T00:00:00Z"),
            Nodes=[new(){Id="node",Name="QA node",RawName="QA node",Protocol="http",Index=0}]};

    [Fact] public void ActualCompletedScopeExcludesSuccessDeclineLocalAndInvalidSubject()
    {
        var a=Record("updated");var b=Record("unchanged");var c=Record("offline");var d=Record("timeout");
        var e=Record("invalid");var f=Record("local",remote:false);var g=Record("declined");
        var h=Record("replaced");var newer=Record("replaced","new");
        SubscriptionRecord[] rows=[a,b,c,d,e,f,g,newer];
        var ledger=new ProfileRetryLedger();
        ledger.BeginOperation();
        ledger.RecordReported(a,a,ProfileRefreshResult.Updated);ledger.RecordReported(b,b,ProfileRefreshResult.Unchanged);
        ledger.RecordReported(c,c,ProfileRefreshResult.Offline);ledger.RecordReported(d,d,ProfileRefreshResult.TimedOut);
        ledger.RecordReported(e,e,ProfileRefreshResult.InvalidProfile);ledger.RecordReported(f,f,ProfileRefreshResult.Offline);
        ledger.RecordReported(g,g,ProfileRefreshResult.Declined);ledger.RecordReported(h,newer,ProfileRefreshResult.Offline);
        var first=ledger.Capture(rows,true,false);Assert.Equal(3,first.OfferedCount);
        Assert.Equal(new[]{c,d,e},ledger.Resolve(first,rows,true,false));
        ledger.BeginOperation();
        ledger.Retire(c);ledger.RecordReported(c,c,ProfileRefreshResult.Unchanged);
        ledger.Retire(d);ledger.RecordReported(d,d,ProfileRefreshResult.TimedOut);
        ledger.Retire(e);ledger.RecordReported(e,e,ProfileRefreshResult.Declined);
        Assert.Empty(ledger.Resolve(first,rows,true,false));
        Assert.Equal(new[]{d},ledger.Resolve(ledger.Capture(rows,true,false),rows,true,false));
    }

    [Fact] public void StartedUnknownDoesNotBecomeAFailureButUnstartedRemains()
    {
        var a=Record("a");var b=Record("b");var ledger=new ProfileRetryLedger();
        ledger.RecordReported(a,a,ProfileRefreshResult.Offline);ledger.RecordReported(b,b,ProfileRefreshResult.Offline);
        var offer=ledger.Capture([a,b],true,false);Assert.Equal(2,offer.OfferedCount);
        ledger.BeginOperation();ledger.Retire(a); // genuine cancelled after entry, no Report
        Assert.Empty(ledger.Resolve(offer,[a,b],true,false));
        Assert.Equal(new[]{b},ledger.Resolve(ledger.Capture([a,b],true,false),[a,b],true,false));
    }

    [Fact] public void RemovedReplacedAmbiguousAndBusyNeverRetargetAnOffer()
    {
        var a=Record("a");var b=Record("b");var c=Record("c");var ledger=new ProfileRetryLedger();
        foreach(var row in new[]{a,b,c})ledger.RecordReported(row,row,ProfileRefreshResult.Offline);
        var offer=ledger.Capture([a,b,c],true,false);
        Assert.Empty(ledger.Resolve(offer,[a,b,c],false,false));
        Assert.Empty(ledger.Resolve(offer,[a,b,c],true,true));
        var replacement=Record("a","new");var duplicate=Record("b");
        Assert.Empty(ledger.Resolve(offer,[replacement,b,duplicate],true,false));
        Assert.Equal(0,ledger.Capture([a,b,c],true,false).OfferedCount); // stale receipt was retired, not revived
    }

    [Fact] public void FailedLocalPreflightBlocksOffersForRemainderOfProcessOnly()
    {
        var a=Record("a");var ledger=new ProfileRetryLedger();
        ledger.RecordReported(a,a,ProfileRefreshResult.Offline);var old=ledger.Capture([a],true,false);
        ledger.BlockUntilReopen();ledger.BlockUntilReopen();ledger.BeginOperation();
        ledger.RecordReported(a,a,ProfileRefreshResult.TimedOut);
        Assert.Empty(ledger.Resolve(old,[a],true,false));Assert.Equal(0,ledger.Capture([a],true,false).OfferedCount);
        var fresh=new ProfileRetryLedger();fresh.RecordReported(a,a,ProfileRefreshResult.TimedOut);
        Assert.Equal(1,fresh.Capture([a],true,false).OfferedCount);
    }

    [Fact] public void OldOfferNeverGainsNewFailuresWithinSameEpoch()
    {
        var a=Record("a");var b=Record("b");var ledger=new ProfileRetryLedger();
        ledger.RecordReported(a,a,ProfileRefreshResult.Offline);
        var old=ledger.Capture([a,b],true,false);
        ledger.RecordReported(b,b,ProfileRefreshResult.TimedOut);
        Assert.Equal(new[]{a},ledger.Resolve(old,[a,b],true,false));
        Assert.Equal(2,ledger.Capture([a,b],true,false).OfferedCount);
    }

    [Fact] public void ExplicitRetryAtScaleDoesNotIncludeSuccessfulRequestsOrSerializedStatus()
    {
        var records=Enumerable.Range(0,1000).Select(i=>Record($"p{i}")).ToArray();
        var ledger=new ProfileRetryLedger();var first=JsonSerializer.Serialize(records[997]);
        for(int i=0;i<records.Length;i++)ledger.RecordReported(records[i],records[i],
            i is 22 or 997 or 998?ProfileRefreshResult.Offline:ProfileRefreshResult.Unchanged);
        var selected=ledger.Resolve(ledger.Capture(records,true,false),records,true,false);
        Assert.Equal(new[]{records[22],records[997],records[998]},selected);
        Assert.Equal(first,JsonSerializer.Serialize(records[997]));
    }

    [Fact] public void RetryLabelsAreBilingualAndDoNotExposeSource()
    {
        Assert.Equal("Retry only 3 failed subscriptions", L.Format($"仅重试 {3} 份失败订阅","en"));
        Assert.Equal("仅重试 3 份失败订阅", L.Format($"仅重试 {3} 份失败订阅","zh-CN"));
        Assert.Equal("Only retry known failures in the library, including subscriptions hidden by search.",
            L.Translate("只重试订阅库中已知失败的项（包括搜索中隐藏的订阅）。","en"));
        Assert.Contains("No request was sent for this subscription.",L.Translate(ProfileRetrySourceUnverified.MessageKey,"en"));
        Assert.Equal(ProfileRetrySourceUnverified.MessageKey,L.Translate(ProfileRetrySourceUnverified.MessageKey,"zh-CN"));
    }

    // Task-owned purely synthetic reversible protector. No DPAPI, private
    // user data, system trust or filesystem outside the isolated temp root.
    internal sealed class Protector : ISecretProtector
    {
        public int Reads {get;private set;}
        public int Writes {get;private set;}
        public byte[] Protect(byte[] bytes){Writes++;return bytes.Select(b=>(byte)(b ^ 0xA5)).ToArray();}
        public byte[] Unprotect(byte[] bytes){Reads++;return bytes.Select(b=>(byte)(b ^ 0xA5)).ToArray();}
    }

    [Fact] public void ExactReadOnlyVaultPreflightPreservesCiphertextAndUndo()
    {
        using var fixture=new VaultFixture();var old=Record("a");fixture.Vault.Upsert(old);
        var next=Record("a","next");fixture.Vault.ReplaceReviewed(old,next);
        var bytes=File.ReadAllBytes(fixture.Path);var count=fixture.Protector.Writes;
        Assert.True(fixture.Vault.MatchesCurrent(next,CancellationToken.None));
        Assert.False(fixture.Vault.MatchesCurrent(old,CancellationToken.None));
        Assert.Equal(bytes,File.ReadAllBytes(fixture.Path));Assert.Equal(count,fixture.Protector.Writes);
        Assert.Equal("a",fixture.Vault.UndoableId);
        Assert.Equal(old.ProviderYaml,fixture.Vault.UndoReviewed(next).ProviderYaml);
    }

    [Theory]
    [InlineData("payload")]
    [InlineData("provider")]
    [InlineData("source")]
    [InlineData("name")]
    [InlineData("timestamp")]
    [InlineData("node")]
    [InlineData("removed")]
    public void DurableChangesCannotVerifyOldOffer(string kind)
    {
        using var fixture=new VaultFixture();var old=Record("a");fixture.Vault.Upsert(old);
        var changed=new SubscriptionRecord{Id=old.Id,
            Name=kind=="name"?"different":old.Name,Source=kind=="source"?"https://other.invalid/sub":old.Source,
            Payload=kind=="payload"?"different":old.Payload,ProviderYaml=kind=="provider"?"different":old.ProviderYaml,
            UpdatedAt=kind=="timestamp"?old.UpdatedAt.AddSeconds(1):old.UpdatedAt,
            Nodes=kind=="node"?[new(){Id="other",Name="other",RawName="other",Protocol="http",Index=0}]:old.Nodes};
        if(kind=="removed")fixture.Vault.Remove(old.Id);else fixture.Vault.Upsert(changed);
        var bytes=File.ReadAllBytes(fixture.Path);int writes=fixture.Protector.Writes;
        Assert.False(fixture.Vault.MatchesCurrent(old,CancellationToken.None));
        Assert.Equal(writes,fixture.Protector.Writes);Assert.Equal(bytes,File.ReadAllBytes(fixture.Path));
    }

    [Fact] public void CancelledVaultPreflightReadsNothingAndDoesNotWrite()
    {
        using var fixture=new VaultFixture();var a=Record("a");fixture.Vault.Upsert(a);
        int reads=fixture.Protector.Reads,writes=fixture.Protector.Writes;
        Assert.ThrowsAny<OperationCanceledException>(()=>fixture.Vault.MatchesCurrent(a,new CancellationToken(true)));
        Assert.Equal(reads,fixture.Protector.Reads);Assert.Equal(writes,fixture.Protector.Writes);
    }

    internal sealed class VaultFixture : IDisposable
    {
        private readonly string _root=System.IO.Path.Combine(System.IO.Path.GetTempPath(),"weave-failed-retry-"+Guid.NewGuid().ToString("N"));
        internal string Path{get;}
        internal Protector Protector{get;}=new();
        internal SubscriptionVault Vault{get;}
        internal VaultFixture(){Directory.CreateDirectory(_root);Path=System.IO.Path.Combine(_root,"synthetic-subscriptions.bin");Vault=new(Path,Protector);}
        public void Dispose(){Directory.Delete(_root,true);}
    }
}
