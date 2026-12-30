namespace Weave.Windows.Core.Tests;

public sealed class LanTransferPublishedAddressTests
{
    private static readonly LanTransferAddressChoice Wifi = new("wifi", "Wi-Fi", "192.168.1.20");
    private static readonly LanTransferAddressChoice Usb = new("usb", "USB", "192.168.1.21");
    private sealed record Fixture(ShareOwnership<object> Owner, LanTransferPublication<object> Published, object Server,
        ulong Revision, LanTransferPublicationSnapshot<object> Snapshot);
    private static Fixture Start()
    {
        var owner=new ShareOwnership<object>();var published=new LanTransferPublication<object>();
        var (revision,retired)=owner.Advance();Assert.Null(retired);
        var server=new object();Assert.True(owner.TryOwn(revision,server));
        Assert.True(published.TryPublish(owner,revision,server,Wifi));
        return new(owner,published,server,revision,published.Current!);
    }

    [Theory]
    [InlineData("missing")]
    [InlineData("same-ip-reassigned")]
    [InlineData("duplicate-across-owners")]
    [InlineData("read-failed")]
    public void ObservedInvalidPublishedAddressDetachesOnlyThatOwnerBeforeCleanup(string reason)
    {
        var f=Start();
        IReadOnlyList<LanTransferAddressChoice>? choices=reason switch
        {
            "missing"=>[Usb],
            "same-ip-reassigned"=>[new("new-owner","Other Wi-Fi",Wifi.Address)],
            "duplicate-across-owners"=>LanTransferAddressCatalog.Choices([new(Wifi.InterfaceId,Wifi.InterfaceName,Wifi.Address,true),new("vpn","VPN",Wifi.Address,false)]),
            "read-failed"=>null,
            _=>throw new InvalidOperationException(),
        };
        var revoked=f.Published.RetireInvalid(f.Owner,f.Snapshot,choices,false);
        Assert.NotNull(revoked);
        Assert.Same(f.Server,revoked.Value.Retired);
        Assert.True(f.Owner.IsCurrent(revoked.Value.Revision));
        Assert.Null(f.Owner.Current);Assert.Null(f.Published.Current);
        Assert.False(f.Owner.ReleaseIfOwned(f.Revision,f.Server));
        Assert.Null(f.Published.RetireInvalid(f.Owner,f.Snapshot,choices,false)); // no double retire
    }

    [Fact]
    public void OtherSelectedAddressDoesNotInvalidateStillCurrentPublishedOwner()
    {
        var f=Start();
        var renamed=Wifi with { InterfaceName="Renamed Wi-Fi" };
        Assert.Null(f.Published.RetireInvalid(f.Owner,f.Snapshot,[Usb,renamed],false));
        Assert.Same(f.Server,f.Owner.Current);
        Assert.Same(f.Snapshot,f.Published.Current);
    }

    [Fact]
    public void CompletedTransferRemainsForItsNaturalRetirementEvenIfAddressNowMissing()
    {
        var f=Start();
        Assert.Null(f.Published.RetireInvalid(f.Owner,f.Snapshot,[],true));
        Assert.True(f.Owner.ReleaseIfOwned(f.Revision,f.Server));
        f.Published.Clear();Assert.Null(f.Published.Current);Assert.Null(f.Owner.Current);
    }

    [Fact]
    public void StaleObservationAndCompletionCannotDetachANewerPublishedGeneration()
    {
        var f=Start();
        var (revision,old)=f.Owner.Advance();Assert.Same(f.Server,old);
        f.Published.Clear();
        var next=new object();Assert.True(f.Owner.TryOwn(revision,next));
        Assert.True(f.Published.TryPublish(f.Owner,revision,next,Usb));
        Assert.Null(f.Published.RetireInvalid(f.Owner,f.Snapshot,null,false));
        Assert.False(f.Owner.ReleaseIfOwned(f.Revision,f.Server));
        Assert.Same(next,f.Owner.Current);
        Assert.Equal(Usb,f.Published.Current!.Address);
    }

    [Fact]
    public void RevokedGenerationCannotRepublishAndUnpublishedStartupHasNoCopyableState()
    {
        var f=Start();
        var (revision,old)=f.Owner.Advance();Assert.Same(f.Server,old);f.Published.Clear();
        Assert.False(f.Published.TryPublish(f.Owner,f.Revision,f.Server,Wifi));
        Assert.Null(f.Published.Current);
        var next=new object();Assert.True(f.Owner.TryOwn(revision,next));
        Assert.Null(f.Published.Current);
        Assert.Null(f.Published.RetireInvalid(f.Owner,f.Snapshot,[],false));
        Assert.Same(next,f.Owner.Current);
        Assert.True(f.Published.TryPublish(f.Owner,revision,next,Usb));
        Assert.Equal(Usb,f.Published.Current!.Address);
    }
    [Fact]
    public void AStaleSnapshotOfSameOwnerAndRevisionCannotRevokeReplacementPublication()
    {
        var f=Start();f.Published.Clear();
        Assert.True(f.Published.TryPublish(f.Owner,f.Revision,f.Server,Usb));
        Assert.Null(f.Published.RetireInvalid(f.Owner,f.Snapshot,[],false));
        Assert.Same(f.Server,f.Owner.Current);
        Assert.Equal(Usb,f.Published.Current!.Address);
    }

    [Fact]
    public void OldLinkClosedFeedbackIsLocalized()
    {
        Assert.Equal("The previous share address changed or could not be confirmed. Its link was revoked; check the network and generate a new link.",
            L.Translate("旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。","en"));
        Assert.Equal("The old link was revoked, but closing the transfer channel has not been confirmed.",
            L.Translate("旧链接已撤销，但通道关闭尚未确认。","en"));
    }
}
