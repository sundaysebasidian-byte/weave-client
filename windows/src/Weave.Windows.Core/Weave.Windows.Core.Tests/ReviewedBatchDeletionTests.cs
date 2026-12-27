namespace Weave.Windows.Core.Tests;

public sealed class ReviewedBatchDeletionTests
{
    private sealed class Fixture : IDisposable
    {
        public readonly string Root=Path.Combine(Path.GetTempPath(),"weave-owned-reviewed-delete-"+Guid.NewGuid().ToString("N"));
        public string Pathname=>Path.Combine(Root,"profiles.vault");
        public readonly TestProtector Protector=new();
        public readonly SubscriptionVault Vault;
        public Fixture()=>Vault=new(Pathname,Protector);
        public SubscriptionVault Reopen()=>new(Pathname,Protector);
        public byte[] Bytes()=>File.ReadAllBytes(Pathname);
        public void Dispose(){if(Directory.Exists(Root))Directory.Delete(Root,true);}
    }
    private sealed class TestProtector : ISecretProtector
    {
        internal int Writes,Reads;
        internal Action? BeforeProtect,BeforeRead;
        public byte[] Protect(byte[] bytes){Writes++;BeforeProtect?.Invoke();return bytes.ToArray();}
        public byte[] Unprotect(byte[] bytes){Reads++;BeforeRead?.Invoke();return bytes.ToArray();}
    }
    private static SubscriptionRecord Profile(string id,string marker="original")=>new()
    {
        Id=id,Name=id,Source="inline://fixture",Payload=marker,ProviderYaml=marker,
        Nodes=[new(){Id="same-node",RawName="node",Name="Node",Protocol="ss",Index=0}],
    };

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(64)]
    public async Task AcknowledgesExactBatchWithOneReadOneWritePreservingOthers(int count)
    {
        using var f=new Fixture();
        var subjects=Enumerable.Range(0,count).Select(i=>Profile("p"+i)).ToArray();
        var retained=Profile("keep");f.Vault.Merge([retained,..subjects]);f.Protector.Reads=f.Protector.Writes=0;
        var ack=await f.Vault.RemoveReviewedBatchAsync(subjects.Reverse().ToArray(),default);
        Assert.Equal(subjects.Reverse(),ack);Assert.Equal(1,f.Protector.Reads);Assert.Equal(1,f.Protector.Writes);
        Assert.Equal("keep",Assert.Single(f.Reopen().List()).Id);
        Assert.Single(Directory.GetFiles(f.Root));
    }

    [Theory]
    [InlineData("replaced")]
    [InlineData("missing")]
    [InlineData("duplicate")]
    [InlineData("empty")]
    public async Task ExactDurableReviewFailureLeavesAllBytesAndUndoUnchanged(string kind)
    {
        using var f=new Fixture();
        var initial=Profile("a","initial");var a=Profile("a");var b=Profile("b");
        f.Vault.Merge([initial,b]);f.Vault.ReplaceReviewed(initial,a);
        if(kind=="replaced")f.Reopen().Upsert(Profile("b","changed"));
        if(kind=="missing")f.Reopen().Remove("b");
        var before=f.Bytes();f.Protector.Writes=0;
        SubscriptionRecord[] requested=kind=="duplicate"?[a,a]:kind=="empty"?[]:[a,b];
        await Assert.ThrowsAsync<InvalidOperationException>(()=>f.Vault.RemoveReviewedBatchAsync(requested,default));
        Assert.Equal(before,f.Bytes());Assert.Equal(0,f.Protector.Writes);Assert.Equal("a",f.Vault.UndoableId);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task CancellationBeforeWriteNeverDeletesAnyRecord(bool cancelWhileRead)
    {
        using var f=new Fixture();using var c=new CancellationTokenSource();
        var a=Profile("a");var b=Profile("b");f.Vault.Merge([a,b]);var before=f.Bytes();f.Protector.Writes=0;
        if(cancelWhileRead)f.Protector.BeforeRead=c.Cancel;else c.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>f.Vault.RemoveReviewedBatchAsync([a,b],c.Token));
        Assert.Equal(before,f.Bytes());Assert.Equal(0,f.Protector.Writes);
    }

    [Fact]
    public async Task CancellationAfterWriteBeginsAcknowledgesWholeBatch()
    {
        using var f=new Fixture();using var c=new CancellationTokenSource();
        var a=Profile("a");var b=Profile("b");f.Vault.Merge([a,b]);f.Protector.BeforeProtect=c.Cancel;
        var ack=await f.Vault.RemoveReviewedBatchAsync([a,b],c.Token);
        Assert.True(c.IsCancellationRequested);Assert.Equal(new[]{a,b},ack);Assert.Empty(f.Reopen().List());
    }

    [Fact]
    public async Task FailedAtomicWriteDoesNotForgetUndoOrPublishPartialData()
    {
        using var f=new Fixture();var initial=Profile("a","before");var a=Profile("a");var b=Profile("b");
        f.Vault.Merge([initial,b]);f.Vault.ReplaceReviewed(initial,a);var before=f.Bytes();
        f.Protector.BeforeProtect=()=>throw new IOException("synthetic protection failure");
        await Assert.ThrowsAsync<IOException>(()=>f.Vault.RemoveReviewedBatchAsync([a,b],default));
        Assert.Equal(before,f.Bytes());Assert.Equal("a",f.Vault.UndoableId);Assert.Single(Directory.GetFiles(f.Root));
        f.Protector.BeforeProtect=null;
        Assert.Equal("before",f.Vault.UndoReviewed(a).Payload);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task UndoRetiredOnlyIfItsExactOwnerWasDeleted(bool deleteUndoOwner)
    {
        using var f=new Fixture();var initial=Profile("a","before");var a=Profile("a");var b=Profile("b");
        f.Vault.Merge([initial,b]);f.Vault.ReplaceReviewed(initial,a);
        await f.Vault.RemoveReviewedBatchAsync(deleteUndoOwner?[a]:[b],default);
        if(deleteUndoOwner)
        {
            Assert.Null(f.Vault.UndoableId);Assert.Throws<InvalidOperationException>(()=>f.Vault.UndoReviewed(a));
            Assert.Equal("b",Assert.Single(f.Reopen().List()).Id);
        }
        else
        {
            Assert.Equal("a",f.Vault.UndoableId);Assert.Equal("before",f.Vault.UndoReviewed(a).Payload);
            Assert.Equal("a",Assert.Single(f.Reopen().List()).Id);
        }
    }
}
