using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class ProfileRefreshTests
{
    private static SubscriptionRecord Record(string id, string source = "https://example.com/profile", string payload = "node") =>
        new() { Id=id, Name=id, Source=source, Payload=payload, ProviderYaml=payload, Nodes=[new() { Id="1", Name="node", RawName="node", Protocol="ss" }] };

    [Fact]
    public void UnchangedIgnoresRefreshClockButNeverDifferentProviderOrVisibleName()
    {
        var original=Record("a");
        Assert.True(ProfileRefresh.SameContents(original,Record("a")));
        Assert.False(ProfileRefresh.SameContents(original,Record("a",payload:"different-password")));
        Assert.False(ProfileRefresh.SameContents(original,Record("a",source:"https://example.org/profile")));
        var renamed = Record("a");renamed.Name="new";
        Assert.False(ProfileRefresh.SameContents(original,renamed));
    }

    [Fact]
    public async Task OneFailedSourceDoesNotStopIndependentProfilesOrFetchLocalFiles()
    {
        var source=new[]{Record("offline"),Record("bad"),Record("timeout"),Record("local","file:///private.txt"),Record("updated"),Record("same"),Record("declined")};
        var attempts=new List<string>();var results=new List<ProfileRefreshResult>();
        await ProfileRefresh.RunBatchAsync(source,(record,_) => {
            attempts.Add(record.Id);
            return record.Id switch {
                "offline"=>throw new HttpRequestException("sensitive"),
                "bad"=>throw new InvalidDataException("sensitive"),
                "timeout"=>throw new TaskCanceledException("one request timeout"),
                "updated"=>Task.FromResult(ProfileRefreshResult.Updated),
                "same"=>Task.FromResult(ProfileRefreshResult.Unchanged),
                _=>Task.FromResult(ProfileRefreshResult.Declined),
            };
        },(_,outcome)=>results.Add(outcome),default);
        Assert.DoesNotContain("local",attempts);
        Assert.Equal([ProfileRefreshResult.Offline,ProfileRefreshResult.InvalidProfile,ProfileRefreshResult.TimedOut,
            ProfileRefreshResult.LocalFile,ProfileRefreshResult.Updated,ProfileRefreshResult.Unchanged,ProfileRefreshResult.Declined],results);
    }

    [Fact]
    public async Task UserCancellationNeverContinuesToOtherProfiles()
    {
        using var cts=new CancellationTokenSource();
        var attempts=0; var reported=0;
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => ProfileRefresh.RunBatchAsync([Record("a"),Record("b")],
            (_,token)=>{attempts++;cts.Cancel();token.ThrowIfCancellationRequested();return Task.FromResult(ProfileRefreshResult.Unchanged);},
            (_,_)=>reported++,cts.Token));
        Assert.Equal(1,attempts);Assert.Equal(0,reported);
    }

    [Fact]
    public async Task StorageFailureStopsBatchRatherThanMislabelAsNetwork()
    {
        var attempts=0;
        await Assert.ThrowsAsync<IOException>(() => ProfileRefresh.RunBatchAsync([Record("a"),Record("b")],
            (_,_)=>{attempts++;throw new IOException("disk unavailable");},(_,_)=>Assert.Fail("Unexpected success"),default));
        Assert.Equal(1,attempts);
    }

    [Fact]
    public void RetiringPriorReportBeforeAttemptIsEphemeralAndDoesNotInventOutcome()
    {
        var a=Record("a");var b=Record("b");
        var original=a.Meta;var peer=b.Meta;var json=JsonSerializer.Serialize(a);
        a.ReportRefresh(ProfileRefreshResult.Offline);
        Assert.NotEqual(original,a.Meta);
        int notifications=0;
        a.PropertyChanged+=(_,args)=>{ if(args.PropertyName=="Meta") notifications++; };
        a.RetireRefreshReport();
        Assert.Equal(original,a.Meta);
        Assert.Equal(peer,b.Meta);
        Assert.Equal(json,JsonSerializer.Serialize(a));
        Assert.Equal(1,notifications);
        // An unacknowledged cancellation has no invented failure and a second
        // retirement must not produce redundant UI notification.
        a.RetireRefreshReport();
        Assert.Equal(1,notifications);
        a.ReportRefresh(ProfileRefreshResult.Unchanged);
        Assert.NotEqual(original,a.Meta);
        Assert.Equal(2,notifications);
        Assert.Equal(json,JsonSerializer.Serialize(a));
    }

    [Fact]
    public void ResultIsPerProfileAndNeverStoredInVault()
    {
        var a=Record("a");var b=Record("b");var meta=b.Meta;var json=JsonSerializer.Serialize(a);
        var raised=false;a.PropertyChanged+=(_,args)=>raised|=args.PropertyName=="Meta";
        a.ReportRefresh(ProfileRefreshResult.Offline);
        Assert.True(raised);Assert.Equal(meta,b.Meta);Assert.Equal(json,JsonSerializer.Serialize(a));
    }
}
