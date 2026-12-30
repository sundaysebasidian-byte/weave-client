using Weave.Windows.Core;
using Xunit;

namespace Weave.Windows.Core.Tests;

public class FilteredConnectionCloseTests
{
    private static readonly Guid A = Guid.Parse("00000000-0000-0000-0000-000000000001");
    private static readonly Guid B = Guid.Parse("00000000-0000-0000-0000-000000000002");
    private static readonly Guid C = Guid.Parse("00000000-0000-0000-0000-000000000003");

    private static LiveConnection Row(Guid id, string host = "example.com", string proto = "TCP") =>
        new(id, host, proto, "", 1, 2);
    private static ConnectionSnapshot Snapshot() => new(1000, [Row(A), Row(B), Row(C, "other.example", "UDP")]);
    private static FilteredConnectionClose Intent() =>
        FilteredConnectionClose.TryCreate(Snapshot(), "example.com", LiveConnectionProtocol.All, [B, A])!;

    [Fact] public void ExactFilteredShownSubsetAndSnapshotIdentity()
    {
        var snapshot = Snapshot();
        var intent = FilteredConnectionClose.TryCreate(snapshot, " example.com ", LiveConnectionProtocol.Tcp, [A,B])!;
        Assert.Equal(2, intent.Count);
        Assert.True(intent.Matches(snapshot, "example.com", LiveConnectionProtocol.Tcp, [A,B]));
        Assert.False(intent.Matches(snapshot with {}, "example.com", LiveConnectionProtocol.Tcp, [A,B]));
        Assert.False(intent.Matches(snapshot, "EXAMPLE.com", LiveConnectionProtocol.Tcp, [A,B]));
        Assert.False(intent.Matches(snapshot, "example.com", LiveConnectionProtocol.All, [A,B]));
        Assert.False(intent.Matches(snapshot, "example.com", LiveConnectionProtocol.Tcp, [B,A]));
        Assert.False(intent.Matches(snapshot, "example.com", LiveConnectionProtocol.Tcp, [A]));
        snapshot.Rows[1] = Row(C);
        Assert.False(intent.Matches(snapshot, "example.com", LiveConnectionProtocol.Tcp, [A,B]));
    }
    [Fact] public void ExplicitProtocolOnlyAndUnknownAreLegitimateFilters()
    {
        var snapshot = new ConnectionSnapshot(50, [Row(A), Row(B, "example.com", "UDP"), Row(C, "example.com", "")]);
        Assert.NotNull(FilteredConnectionClose.TryCreate(snapshot, "", LiveConnectionProtocol.Tcp, [A]));
        Assert.NotNull(FilteredConnectionClose.TryCreate(snapshot, " ", LiveConnectionProtocol.Unknown, [C]));
        Assert.Null(FilteredConnectionClose.TryCreate(snapshot, "", LiveConnectionProtocol.All, [A,B,C]));
        Assert.Null(FilteredConnectionClose.TryCreate(snapshot, "", (LiveConnectionProtocol)99, [C]));
    }
    [Fact] public void IncompleteOrExtraOrDuplicateOrUnownedRowsFailClosed()
    {
        var snapshot = Snapshot();
        foreach (Guid[] ids in new Guid[][] { [], [A], [A,B,C], [A,A], [A,Guid.Empty], [A,Guid.NewGuid()] })
            Assert.Null(FilteredConnectionClose.TryCreate(snapshot, "example.com", LiveConnectionProtocol.All, ids));
        Assert.Null(FilteredConnectionClose.TryCreate(new(3, [Row(A), Row(A), Row(B)]), "example.com", LiveConnectionProtocol.All, [A,B]));
        Assert.Null(FilteredConnectionClose.TryCreate(new(1, [Row(A), Row(B)]), "example.com", LiveConnectionProtocol.All, [A,B]));
    }
    [Fact] public void CapIsExactAndNoGlobalHiddenRowsRequested()
    {
        var rows = Enumerable.Range(1,9).Select(i => Row(new Guid(i,0,0,new byte[8]))).ToArray();
        Assert.NotNull(FilteredConnectionClose.TryCreate(new(999, rows[..8]), "example", LiveConnectionProtocol.All, rows[..8].Select(r=>r.Id).ToArray()));
        Assert.Null(FilteredConnectionClose.TryCreate(new(999, rows), "example", LiveConnectionProtocol.All, rows.Select(r=>r.Id).ToArray()));
    }
    [Fact] public async Task SequentialActualAcknowledgementsUseFrozenExactOrder()
    {
        var source = Snapshot();
        Guid[] visible = [B,A];
        var intent = FilteredConnectionClose.TryCreate(source, "example.com", LiveConnectionProtocol.All, visible)!;
        visible[0] = C;
        var entered = new List<Guid>();
        using var next = new SemaphoreSlim(0);
        var second = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var run = intent.RunAsync(()=>true, async (id, ct)=> { entered.Add(id); if(id==A) second.SetResult(); await next.WaitAsync(ct); }, default);
        Assert.Equal(new[]{B},entered);
        next.Release();
        await second.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal(new[]{B,A},entered);
        next.Release();
        var receipt = await run;
        Assert.True(receipt.Complete);
        Assert.Equal(2, receipt.Acknowledged);
    }
    [Fact] public async Task FirstUnacknowledgedStopsWithoutRetry()
    {
        var ids = new List<Guid>();
        var receipt = await Intent().RunAsync(()=>true,(id,ct)=>{ids.Add(id);throw new InvalidDataException();},default);
        Assert.Equal(new[]{B},ids);
        Assert.Equal(new FilteredConnectionClose.Receipt(0,2),receipt);
    }
    [Fact] public async Task SecondFailureRetainsPreciseAcknowledgedCount()
    {
        var ids = new List<Guid>();
        var receipt = await Intent().RunAsync(()=>true,(id,ct)=>{ids.Add(id); if(id==A) throw new HttpRequestException(); return Task.CompletedTask;},default);
        Assert.Equal(new[]{B,A},ids);
        Assert.Equal(new FilteredConnectionClose.Receipt(1,2),receipt);
    }
    [Fact] public async Task RetiredOwnerBeforeOrDuringBatchNeverDispatchesNext()
    {
        var ids = new List<Guid>();
        var intent=Intent();
        var owner=false;
        Assert.Equal(0,(await intent.RunAsync(()=>owner,(id,ct)=>{ids.Add(id);return Task.CompletedTask;},default)).Acknowledged);
        Assert.Empty(ids);
        owner=true;
        var receipt=await intent.RunAsync(()=>owner,(id,ct)=>{ids.Add(id);owner=false;return Task.CompletedTask;},default);
        Assert.Equal(new[]{B},ids);
        Assert.Equal(1,receipt.Acknowledged);
    }
    [Fact] public async Task CancellationDuringAdmissionOrAfterAcknowledgementStops()
    {
        var ids = new List<Guid>();
        using var canceled = new CancellationTokenSource();
        canceled.Cancel();
        var intent=Intent();
        var result=await intent.RunAsync(()=>true,(id,ct)=>{ids.Add(id);return Task.CompletedTask;},canceled.Token);
        Assert.Equal(0,result.Acknowledged); Assert.Empty(ids);
        using var during = new CancellationTokenSource();
        result=await intent.RunAsync(()=>{during.Cancel();return true;},(id,ct)=>{ids.Add(id);return Task.CompletedTask;},during.Token);
        Assert.Equal(0,result.Acknowledged); Assert.Empty(ids);
        using var after = new CancellationTokenSource();
        result=await intent.RunAsync(()=>true,(id,ct)=>{ids.Add(id);after.Cancel();return Task.CompletedTask;},after.Token);
        Assert.Equal(new[]{B},ids); Assert.Equal(1,result.Acknowledged);
    }
}
