using System.Collections.ObjectModel;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class ProfileDisplayRenameTests
{
    private static SubscriptionRecord Record(string id="id",string name="Original",string source="https://fixture.invalid/sub",string payload="before")=>new()
    {
        Id=id,Name=name,Source=source,Payload=payload,ProviderYaml=payload,UpdatedAt=DateTimeOffset.UnixEpoch,
        Nodes=[new ProxyNode{Id="node-"+id,Name="Stable node",RawName="Stable node",Protocol="http",Index=0}],
    };

    private sealed class Protector:ISecretProtector
    {
        internal int Writes,Reads;
        internal Action? BeforeProtect,BeforeUnprotect;
        public byte[] Protect(byte[] plain){Writes++;BeforeProtect?.Invoke();return plain.Select(x=>(byte)(x^0x5a)).ToArray();}
        public byte[] Unprotect(byte[] cipher){Reads++;BeforeUnprotect?.Invoke();return cipher.Select(x=>(byte)(x^0x5a)).ToArray();}
    }
    private sealed class Fixture:IDisposable
    {
        private readonly string root=Path.Combine(Path.GetTempPath(),"name-rename-owned-"+Guid.NewGuid().ToString("N"));
        internal string PathName=>Path.Combine(root,"vault");
        internal readonly Protector Secrets=new();
        internal SubscriptionVault Vault{get;}
        internal Fixture()=>Vault=new(PathName,Secrets);
        internal byte[] Bytes()=>File.ReadAllBytes(PathName);
        public void Dispose(){if(Directory.Exists(root))Directory.Delete(root,true);}
    }

    [Theory]
    [InlineData("Original","Original")]
    [InlineData("  我的订阅  ","我的订阅")]
    [InlineData("Name with spaces","Name with spaces")]
    [InlineData("日本 🇯🇵","日本 🇯🇵")]
    public void ValidDisplayNamesTrimWithoutChangingContent(string text,string expected)
    {Assert.True(ProfileDisplayRename.TryNormalize(text,out var name));Assert.Equal(expected,name);}

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("name\n")]
    [InlineData("name\u200d")]
    [InlineData("name\u202e")]
    [InlineData("name\0")]
    public void InvalidNameRejectedBeforeIo(string? text)
    {Assert.False(ProfileDisplayRename.TryNormalize(text,out _));}

    [Fact]
    public void StrictUnicodeAndLength()
    {
        Assert.True(ProfileDisplayRename.TryNormalize(new string('x',64),out _));
        Assert.False(ProfileDisplayRename.TryNormalize(new string('x',65),out _));
        Assert.False(ProfileDisplayRename.TryNormalize("\uD800",out _));
    }

    [Theory]
    [InlineData("https://fixture.invalid/sub")]
    [InlineData("local-fixture.yaml")]
    [InlineData("clipboard://manual/00000000000000000000000000000001")]
    public void ActualVaultRenameOnlyChangesDisplayField(string source)
    {
        using var f=new Fixture();
        var original=Record(source:source);f.Vault.Upsert(original);
        Assert.True(f.Vault.RenameDisplayName(original,original.Name,"  新名称  ",default));
        var restored=Assert.Single(new SubscriptionVault(f.PathName,f.Secrets).List());
        Assert.Equal("Original",original.Name);Assert.Equal("新名称",restored.Name);
        restored.Name=original.Name;Assert.True(SubscriptionVault.SameProfile(original,restored));
        Assert.Equal(2,f.Secrets.Writes);Assert.Null(f.Vault.UndoableId);
    }

    [Fact]
    public void SameNameInvalidNameAndLegacyIdentityNeverWrite()
    {
        using var f=new Fixture();var original=Record();f.Vault.Upsert(original);var prior=f.Bytes();int reads=f.Secrets.Reads;
        Assert.False(f.Vault.RenameDisplayName(original,original.Name," Original ",default));
        Assert.Equal(reads+1,f.Secrets.Reads);
        Assert.Throws<InvalidOperationException>(()=>f.Vault.RenameDisplayName(original,original.Name,"\u200D",default));
        Assert.Equal(reads+1,f.Secrets.Reads);
        Assert.Equal(prior,f.Bytes());Assert.Equal(1,f.Secrets.Writes);
        var legacy=Record("legacy","Legacy",AnonymousClipboardImport.ManualSource);
        f.Vault.Upsert(legacy);prior=f.Bytes();reads=f.Secrets.Reads;
        Assert.False(ProfileDisplayRename.CanRename(legacy));
        Assert.Throws<InvalidOperationException>(()=>f.Vault.RenameDisplayName(legacy,legacy.Name,"New",default));
        Assert.Equal(reads,f.Secrets.Reads);Assert.Equal(prior,f.Bytes());Assert.Equal(2,f.Secrets.Writes);
    }

    [Fact]
    public void StaleOldNameOrChangedDurablePayloadRefusesRename()
    {
        using var f=new Fixture();var original=Record();f.Vault.Upsert(original);
        Assert.Throws<InvalidOperationException>(()=>f.Vault.RenameDisplayName(original,"Wrong","New",default));
        var changed=Record(payload:"different");f.Vault.Upsert(changed);var prior=f.Bytes();
        Assert.Throws<InvalidOperationException>(()=>f.Vault.RenameDisplayName(original,original.Name,"New",default));
        Assert.Equal(2,f.Secrets.Writes);Assert.Equal(prior,f.Bytes());
    }

    [Fact]
    public void SameProfileContentUndoRestoresOldConfigurationAndLatestDisplayName()
    {
        using var f=new Fixture();var old=Record(name:"Old name",payload:"old");var newer=Record(name:"Reviewed",payload:"new");
        f.Vault.Upsert(old);f.Vault.ReplaceReviewed(old,newer);var prior=f.Secrets.Writes;
        Assert.Equal(newer.Id,f.Vault.UndoableId);
        Assert.True(f.Vault.RenameDisplayName(newer,newer.Name,"First rename",default));
        var first=Assert.Single(f.Vault.List());
        Assert.True(f.Vault.RenameDisplayName(first,first.Name,"Latest rename",default));
        var current=Assert.Single(f.Vault.List());
        Assert.Equal(prior+2,f.Secrets.Writes);Assert.Equal(newer.Id,f.Vault.UndoableId);
        var restored=f.Vault.UndoReviewed(current);
        Assert.Equal("Latest rename",restored.Name);Assert.Equal("old",restored.ProviderYaml);Assert.Equal(old.Id,restored.Id);
        Assert.Equal(old.Nodes.Single().Id,restored.Nodes.Single().Id);Assert.Null(f.Vault.UndoableId);
        Assert.True(SubscriptionVault.SameProfile(restored,Assert.Single(f.Vault.List())));
    }

    [Fact]
    public void RenameOtherProfileDoesNotConsumeOrAlterExistingContentUndo()
    {
        using var f=new Fixture();var old=Record("first","Old","https://fixture.invalid/a","old");var updated=Record("first","Reviewed","https://fixture.invalid/a","new");
        var other=Record("other","Other","https://fixture.invalid/b","data");
        f.Vault.Upsert(old);f.Vault.Upsert(other);f.Vault.ReplaceReviewed(old,updated);
        Assert.True(f.Vault.RenameDisplayName(other,other.Name,"Other renamed",default));
        Assert.Equal(updated.Id,f.Vault.UndoableId);
        var restored=f.Vault.UndoReviewed(updated);
        Assert.Equal("Old",restored.Name);Assert.Equal("old",restored.ProviderYaml);
        Assert.Equal("Other renamed",f.Vault.List().Single(x=>x.Id==other.Id).Name);
    }

    [Fact]
    public void ExistingUndoWithoutRenameStillRestoresPreviousDisplayName()
    {
        using var f=new Fixture();var a=Record(name:"Before");var b=Record(name:"After",payload:"new");
        f.Vault.Upsert(a);f.Vault.ReplaceReviewed(a,b);
        Assert.Equal("Before",f.Vault.UndoReviewed(b).Name);
    }

    [Fact]
    public void FailedRenameKeepsPreviousBytesLiveNameAndUndoDigest()
    {
        using var f=new Fixture();var before=Record(payload:"old");var updated=Record(name:"Current",payload:"new");
        f.Vault.Upsert(before);f.Vault.ReplaceReviewed(before,updated);
        var saved=f.Bytes();f.Secrets.BeforeProtect=()=>throw new IOException("synthetic failed write");
        Assert.Throws<IOException>(()=>f.Vault.RenameDisplayName(updated,updated.Name,"Failed rename",default));
        f.Secrets.BeforeProtect=null;
        Assert.Equal(saved,f.Bytes());Assert.Equal("Current",updated.Name);Assert.Equal(updated.Id,f.Vault.UndoableId);
        var restored=f.Vault.UndoReviewed(updated);Assert.Equal(before.Name,restored.Name);Assert.Equal("old",restored.ProviderYaml);
    }

    [Fact]
    public void StaleExternalChangeCannotRebindUnrelatedUndoDigest()
    {
        using var f=new Fixture();var before=Record(payload:"old");var updated=Record(payload:"new");
        f.Vault.Upsert(before);f.Vault.ReplaceReviewed(before,updated);
        var external=Record(payload:"external");
        new SubscriptionVault(f.PathName,f.Secrets).Upsert(external);
        var prior=f.Bytes();var count=f.Secrets.Writes;
        Assert.Throws<InvalidOperationException>(()=>f.Vault.RenameDisplayName(external,external.Name,"Renamed",default));
        Assert.Equal(prior,f.Bytes());Assert.Equal(count,f.Secrets.Writes);Assert.Equal(updated.Id,f.Vault.UndoableId);
    }

    [Fact]
    public void CancellationBeforeCommitNoWriteButDuringAtomicSaveAcknowledged()
    {
        using var f=new Fixture();var original=Record();f.Vault.Upsert(original);var prior=f.Bytes();
        using var early=new CancellationTokenSource();
        f.Secrets.BeforeUnprotect=()=>early.Cancel();
        Assert.Throws<OperationCanceledException>(()=>f.Vault.RenameDisplayName(original,original.Name,"Canceled",early.Token));
        f.Secrets.BeforeUnprotect=null;Assert.Equal(prior,f.Bytes());Assert.Equal(1,f.Secrets.Writes);
        using var late=new CancellationTokenSource();f.Secrets.BeforeProtect=()=>late.Cancel();
        Assert.True(f.Vault.RenameDisplayName(original,original.Name,"Acknowledged",late.Token));Assert.True(late.IsCancellationRequested);
        f.Secrets.BeforeProtect=null;Assert.Equal("Acknowledged",Assert.Single(f.Vault.List()).Name);Assert.Equal(2,f.Secrets.Writes);
    }

    [Fact]
    public void ActualLivePublicationRetainsReferenceHealthRefreshQuotaAndOnlyNameNotifications()
    {
        var row=Record();var now=DateTimeOffset.UnixEpoch;
        row.AcceptProviderUsage(new(now,ProviderUsageObservation.Parse("upload=10;download=20;total=100",now)));
        row.Health=.5;row.ReportRefresh(ProfileRefreshResult.Offline);
        var originalMeta=row.Meta;var quota=row.ProviderUsage;var node=row.Nodes.Single();var evidence=new List<string?>();
        row.PropertyChanged+=(sender,args)=>evidence.Add(args.PropertyName);
        row.PublishDisplayName("Renamed");
        Assert.Equal("Renamed",row.Name);Assert.Equal("R",row.Monogram);Assert.Equal(.5,row.Health);
        Assert.Equal(originalMeta,row.Meta);Assert.Same(quota,row.ProviderUsage);Assert.Same(node,row.Nodes.Single());
        Assert.Equal(new[]{nameof(SubscriptionRecord.Name),nameof(SubscriptionRecord.Monogram)},evidence);
        row.PublishDisplayName("Renamed");Assert.Equal(2,evidence.Count);
    }

    [Fact]
    public void ActualDeferredRouteLabelsRefreshOnSameProfileRenameWithoutChangingRoutes()
    {
        var record=Record();var rows=new ObservableCollection<WindowsAppRoute>{new(){ProcessName="fixture.exe",DisplayName="Fixture",Target=RouteTarget.Fixed(record.Id,record.Nodes.Single().Id)}};
        var original=rows.Single();var before=JsonSerializer.Serialize(rows);
        var profiles=new ObservableCollection<SubscriptionRecord>{record};var queue=new Queue<Action>();int callbacks=0;
        using var projection=new RouteTargetLabelProjection(profiles,rows,()=>true,action=>{queue.Enqueue(action);return true;},presentationCommitted:()=>callbacks++);
        Drain(queue);Assert.Contains("Original",original.TargetLabel);
        record.PublishDisplayName("Renamed");
        Assert.Contains("Original",original.TargetLabel);
        projection.RefreshProfileLabels();projection.RefreshProfileLabels();Assert.Single(queue);
        Drain(queue);Assert.Equal(2,callbacks);Assert.Contains("Renamed",original.TargetLabel);
        Assert.Same(original,Assert.Single(SavedRouteSearch.Filter(rows,"Renamed")));
        Assert.Empty(SavedRouteSearch.Filter(rows,"Original"));Assert.Equal(before,JsonSerializer.Serialize(rows));
        Assert.Same(record,profiles.Single());
    }
    private static void Drain(Queue<Action> queue){while(queue.TryDequeue(out var action))action();}
}
