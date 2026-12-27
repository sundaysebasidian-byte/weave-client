namespace Weave.Windows.Core.Tests;

public sealed class LanReceivePreviewStateTests
{
    private static TransferSubscription Row(string name="A")=>new(name,"inline://fixture","synthetic");

    [Theory]
    [InlineData("", "123456",false)]
    [InlineData("   ", "123456",false)]
    [InlineData("weave://fixture","12345",false)]
    [InlineData("weave://fixture","1234567",false)]
    [InlineData("weave://fixture","１２３４５６",false)]
    [InlineData("weave://fixture","12 456",false)]
    [InlineData("weave://fixture","000001",true)]
    public void SubmitRequiresExactSixAsciiDigitsAndNonemptyDraft(string link,string code,bool valid)
        =>Assert.Equal(valid,LanReceivePreviewState.CanSubmit(link,code));

    [Fact]
    public void DraftLengthDoesNotSilentlyTruncate()
    {
        Assert.True(LanReceivePreviewState.CanSubmit(new string('x',2048),"123456"));
        Assert.False(LanReceivePreviewState.CanSubmit(new string('x',2049),"123456"));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void AnyEditRetiresOldTicketAndOldCompletionCannotPublish(bool link)
    {
        var state=new LanReceivePreviewState();var old=state.Begin();
        Assert.True(link?state.LinkChanged():state.CodeChanged());Assert.False(state.Owns(old));
        if(link)
        {
            Assert.Throws<InvalidOperationException>(()=>state.Begin());
            Assert.True(state.TakeCodeClear());Assert.False(state.TakeCodeClear());
        }
        var current=state.Begin();
        Assert.Null(state.TryPublish(old,[Row("old")],default));Assert.True(state.Owns(current));
        Assert.NotNull(state.TryPublish(current,[Row()],default));
        Assert.False(state.Owns(old));Assert.False(state.Owns(current));Assert.NotNull(state.Current);
    }

    [Fact]
    public void ReplacingSameValuedOfferNeverGrantsItsOldAuthority()
    {
        var state=new LanReceivePreviewState();var previous=Row();var old=state.TryPublish(state.Begin(),[previous],default)!;
        var now=Row();Assert.Equal(previous,now);Assert.NotSame(previous,now);
        var current=state.TryPublish(state.Begin(),[now],default)!;
        Assert.False(state.TrySelect(old,[previous],out _));Assert.False(state.TrySelect(current,[previous],out _));
        Assert.True(state.TrySelect(current,[now],out var selected));Assert.Same(now,Assert.Single(selected));
        Assert.False(state.RetireOwner(old));Assert.Same(current,state.Current);
        Assert.True(state.RetireOwner(current));Assert.Null(state.Current);
    }

    [Fact]
    public void ExactSelectedSubsetIsImmutableAndNeverAcceptsDuplicateOrForeignMembers()
    {
        var state=new LanReceivePreviewState();var one=Row("one");var two=Row("two");TransferSubscription[] wire=[one,two];
        var offer=state.TryPublish(state.Begin(),wire,default)!;wire[0]=Row("replacement");
        Assert.Same(one,offer.Items[0]);
        Assert.True(state.TrySelect(offer,[two],out var selected));Assert.Same(two,Assert.Single(selected));
        Assert.False(state.TrySelect(offer,[],out _));Assert.False(state.TrySelect(offer,[one,one],out _));
        Assert.False(state.TrySelect(offer,[one,Row("two")],out _));
    }

    [Theory]
    [InlineData(0)]
    [InlineData(65)]
    public void InvalidWireCountsCannotPublish(int count)
    {
        var state=new LanReceivePreviewState();var ticket=state.Begin();
        Assert.Throws<InvalidDataException>(()=>state.TryPublish(ticket,Enumerable.Range(0,count).Select(i=>Row(i.ToString())).ToArray(),default));
        Assert.Null(state.Current);Assert.True(state.RetireOwner(ticket));
    }

    [Fact]
    public void DuplicateObjectWireRejectedAndCanceledCurrentCannotPublish()
    {
        var state=new LanReceivePreviewState();var ticket=state.Begin();var row=Row();
        Assert.Throws<InvalidDataException>(()=>state.TryPublish(ticket,[row,row],default));Assert.Null(state.Current);
        using var c=new CancellationTokenSource();c.Cancel();
        Assert.ThrowsAny<OperationCanceledException>(()=>state.TryPublish(ticket,[row],c.Token));
        Assert.Null(state.Current);Assert.True(state.RetireOwner(ticket));
    }

    [Fact]
    public void NullAuthorityNeverMatchesIdleState()
    {
        var state=new LanReceivePreviewState();
        Assert.False(state.Owns(null!));Assert.False(state.RetireOwner(null!));
        Assert.Null(state.TryPublish(null!,[Row()],default));Assert.False(state.TrySelect(null!,[Row()],out _));
        Assert.Null(state.Current);
    }

    [Fact]
    public void TransferMergeChecksCancellationInsideStoreBeforeWriteAndAcknowledgesLateCancellation()
    {
        var path=Path.Combine(Path.GetTempPath(),"weave-owned-receive-"+Guid.NewGuid().ToString("N"));
        try
        {
            var protector=new Protector();var vault=new SubscriptionVault(Path.Combine(path,"vault"),protector);
            SubscriptionRecord Profile(string id)=>new(){Id=id,Name=id,Source="inline://fixture",Payload="test",ProviderYaml="test"};
            var old=Profile("old");var add=Profile("new");vault.Merge([old]);var bytes=File.ReadAllBytes(Path.Combine(path,"vault"));
            using var first=new CancellationTokenSource();protector.Read=first.Cancel;
            Assert.ThrowsAny<OperationCanceledException>(()=>vault.Merge([add],first.Token));
            Assert.Equal(bytes,File.ReadAllBytes(Path.Combine(path,"vault")));protector.Read=null;
            using var second=new CancellationTokenSource();protector.Write=second.Cancel;
            vault.Merge([add],second.Token);
            Assert.True(second.IsCancellationRequested);Assert.Equal(new[]{"old","new"},vault.List().Select(x=>x.Id));
        }
        finally{if(Directory.Exists(path))Directory.Delete(path,true);}
    }
    private sealed class Protector:ISecretProtector
    {
        internal Action? Read,Write;
        public byte[] Protect(byte[] input){Write?.Invoke();return input.ToArray();}
        public byte[] Unprotect(byte[] input){Read?.Invoke();return input.ToArray();}
    }
}
