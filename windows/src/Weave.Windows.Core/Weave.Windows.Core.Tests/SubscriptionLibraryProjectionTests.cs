using System.Collections.ObjectModel;
using System.Text.Json;
using System.Runtime.InteropServices;
using Weave.Windows.Core;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionLibraryProjectionTests
{
    private static readonly DateTimeOffset Epoch = DateTimeOffset.FromUnixTimeSeconds(1800000000);
    private static SubscriptionRecord Profile(string id, string name, bool remote = true, int age = 0, int nodes = 0)
    {
        var row = new SubscriptionRecord
        {
            Id = id, Name = name, Source = remote ? "https://fixture.invalid/" + id : "file:" + id,
            Payload = "", ProviderYaml = "", UpdatedAt = Epoch.AddDays(age)
        };
        for (var i = 0; i < nodes; i++) row.Nodes.Add(new ProxyNode { Id = id + i, Name = id + i, Protocol = "http" });
        return row;
    }
    private static void Read(SubscriptionRecord row, string? header, int received = 0) =>
        row.AcceptProviderUsage(new(Epoch.AddSeconds(received), ProviderUsageObservation.Parse(header, Epoch.AddSeconds(received))));
    private static IEnumerable<SubscriptionRecord> View(IEnumerable<SubscriptionRecord> input, LibrarySourceFilter filter = LibrarySourceFilter.All,
        LibraryOrder order = LibraryOrder.Original, string query = "") =>
        SubscriptionLibraryProjection.Project(input, new(query), filter, order);

    [Fact]
    public void OriginalEmptyOrWhitespaceQueryPreservesExactLiveCollection()
    {
        var store = new ObservableCollection<SubscriptionRecord> { Profile("a", "Alpha") };
        var original = View(store); Assert.Same(store, original); Assert.Same(store, View(store, query: "　\t"));
        var added = Profile("b", "Beta", false); store.Add(added);
        Assert.Same(added, original.Last());
    }

    private static void FiltersSourceAndDisplayedNameTogether(LibrarySourceFilter source, string query, string expected)
    {
        var store = new[] { Profile("a", "Alpha 1"), Profile("b", "Alpha 12 Local", false),
            Profile("c", "Alpha 2"), Profile("d", "Local only", false) };
        var actual = View(store, source, query: query).ToArray();
        Assert.Equal(expected, string.Join(",", actual.Select(row => row.Id)));
        Assert.All(actual, row => Assert.Same(store.Single(r => r.Id == row.Id), row));
    }

    // Public Theory uses scalar data to keep internal implementation enums out of public signatures.
    [Theory]
    [InlineData(0, "", "a,b,c,d")]
    [InlineData(1, "", "a,c")]
    [InlineData(2, "", "b,d")]
    [InlineData(1, "ALPHA", "a,c")]
    [InlineData(2, "alpha", "b")]
    [InlineData(0, " alpha ２", "c")]
    [InlineData(0, "fixture.invalid", "")]
    [InlineData(1, "Local only", "")]
    public void SourceAndNameMatrix(int source, string query, string expected) =>
        FiltersSourceAndDisplayedNameTogether((LibrarySourceFilter)source, query, expected);

    [Theory]
    [InlineData(0, "u,a,b,f,c,d,z")]
    [InlineData(1, "b,f,c,a,u,d,z")]
    [InlineData(2, "c,b,f,a,u,d,z")]
    [InlineData(3, "b,f,a,d,u,c,z")]
    [InlineData(4, "c,d,a,b,f,u,z")]
    public void StableOrdersKeepUnknownLastAndSameOriginalReferences(int rawOrder, string expected)
    {
        var u = Profile("u", "Unknown", age:1, nodes:0);
        var a = Profile("a", "Alpha", age:3, nodes:4); Read(a, "upload=1;download=1;total=12;expire=1900000000");
        var b = Profile("b", "Beta", age:5, nodes:2); Read(b, "upload=2;download=3;total=10;expire=1810000000");
        var f = Profile("f", "Tie", age:5, nodes:2); Read(f, "upload=1;download=4;total=10;expire=1810000000");
        var c = Profile("c", "Exhausted", age:1, nodes:7); Read(c, "upload=9223372036854775807;download=9223372036854775807;total=1;expire=1850000000");
        var d = Profile("d", "Missing denominator", age:2, nodes:7); Read(d, "upload=1;download=2;total=0");
        var z = Profile("z", "Local", false, age:0, nodes:0); Read(z, "upload=1;download=2;total=3;expire=1801000000");
        var rows = new[] { u,a,b,f,c,d,z };
        var snapshot = JsonSerializer.Serialize(rows);
        var sorted = View(rows, order:(LibraryOrder)rawOrder).ToArray();
        Assert.Equal(expected, string.Join(",", sorted.Select(row => row.Id)));
        Assert.All(sorted, row => Assert.Same(rows.Single(r => r.Id == row.Id), row));
        Assert.Equal(snapshot, JsonSerializer.Serialize(rows));
        Assert.Null(z.ProviderUsage); Assert.Equal(0UL, c.ProviderUsage!.Observation!.RemainingBytes);
    }

    [Fact]
    public void LocalRowTooltipNeverSuggestsRefreshingForProviderQuota()
    {
        var local = Profile("local","Local",false); Read(local, "upload=1;download=1;total=10");
        Assert.Null(local.ProviderUsage);
        var localHelp = local.ProviderUsageHelp;
        Assert.Contains(localHelp, new[] { "本地来源没有服务商额度。", "Local sources have no provider quota." });
        Assert.Equal("Local sources have no provider quota.", L.Translate("本地来源没有服务商额度。", "en"));
        Assert.Equal("本地来源没有服务商额度。", L.Translate("本地来源没有服务商额度。", "zh-CN"));
        var remote = Profile("remote","Remote");
        Assert.DoesNotContain(remote.ProviderUsageHelp, new[] { "本地来源没有服务商额度。", "Local sources have no provider quota." });
    }

    [Fact]
    public void ExpiryAndRemainingAreIndependentUnknownFacts()
    {
        var missing = Profile("missing","A"); Read(missing, "upload=1;download=2;total=0;expire=1890000000");
        var remaining = Profile("remaining","B"); Read(remaining, "upload=1;download=2;total=7");
        var notReported = Profile("notReported","C"); Read(notReported, null);
        var input = new[] { notReported, remaining, missing };
        Assert.Equal(new[] { missing,notReported,remaining }, View(input, order:LibraryOrder.Expiry));
        Assert.Equal(new[] { remaining,notReported,missing }, View(input, order:LibraryOrder.Remaining));
        Read(missing, null, 1);
        Assert.Equal(input, View(input, order:LibraryOrder.Expiry));
    }

    [Theory]
    [InlineData(99, 0)]
    [InlineData(0, 99)]
    [InlineData(-1, 4)]
    public void InvalidViewOptionsCannotSilentlyActAsDefault(int source, int order) =>
        Assert.Throws<ArgumentOutOfRangeException>(() => View(Array.Empty<SubscriptionRecord>(),
            (LibrarySourceFilter)source, (LibraryOrder)order));

    [Fact]
    public void CurrentQuotaChangesCoalesceWithoutProjectionInsidePublication()
    {
        var rows = Enumerable.Range(0,500).Select(i => Profile(i.ToString(), "Profile "+i)).ToArray();
        var queue = new Queue<Action>(); int calls = 0; SubscriptionRecord[]? projected = null;
        using var observer = new SubscriptionQuotaSortObserver(a => { queue.Enqueue(a); return true; },
            () => { calls++; projected = View(rows, order:LibraryOrder.Remaining).ToArray(); });
        observer.Reconcile(rows,true);
        for(int i=0;i<64;i++)Read(rows[i],$"upload=2;download=2;total={100-i}");
        Assert.Equal(0,calls); Assert.Single(queue);
        queue.Dequeue()(); Assert.Equal(1,calls); Assert.Same(rows[63],projected![0]);
        Read(rows[0],"upload=1;download=1;total=2",1); Assert.Single(queue);
        queue.Dequeue()(); Assert.Equal(2,calls); Assert.Same(rows[0],projected![0]);
    }

    [Fact]
    public void ExactVisibleOwnerRetiresReplacedHiddenAndInactiveRows()
    {
        var old = Profile("same","A"); var fresh = Profile("same","A");
        var hidden = Profile("hidden","B"); var local = Profile("local","C",false);
        var queue = new Queue<Action>(); int calls = 0;
        using var observer = new SubscriptionQuotaSortObserver(a => { queue.Enqueue(a); return true; }, () => calls++);
        observer.Reconcile(new[]{old,hidden,local},true);
        Read(old, "upload=1;download=1;total=5"); Assert.Single(queue);
        observer.Reconcile(new[]{fresh,local},true);
        Read(old,null,1); Read(hidden,null,1); Read(local,null,1);
        Assert.Single(queue); queue.Dequeue()(); Assert.Equal(1,calls);
        Read(old,null,2); Read(hidden,null,2); Read(local,null,2); Assert.Empty(queue);
        Read(fresh,null,1); Assert.Single(queue);
        observer.Reconcile(new[]{fresh},false);
        queue.Dequeue()(); Assert.Equal(1,calls);
        Read(fresh,null,2); Assert.Empty(queue);
    }

    [Fact]
    public void DisposeRetiresAlreadyQueuedWorkAndUnsubscribes()
    {
        var row = Profile("a","A"); var queue = new Queue<Action>(); int calls = 0;
        var observer = new SubscriptionQuotaSortObserver(a=>{queue.Enqueue(a);return true;},()=>calls++);
        observer.Reconcile(new[]{row},true); Read(row,null); Assert.Single(queue);
        observer.Dispose(); observer.Dispose(); queue.Dequeue()(); Assert.Equal(0,calls);
        observer.Reconcile(new[]{row},true); Read(row,null,1); Assert.Empty(queue);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    public void FailedDispatcherAdmissionCanRecoverAndNeverBreaksQuotaPublication(int mode)
    {
        var row = Profile("a","A"); var queue = new Queue<Action>(); int attempt=0, calls=0;
        using var observer = new SubscriptionQuotaSortObserver(a=>
        {
            if(attempt++ == 0) return mode switch { 0=>false,1=>throw new InvalidOperationException(),_=>throw new COMException() };
            queue.Enqueue(a); return true;
        },()=>calls++);
        observer.Reconcile(new[]{row},true);
        Read(row,null); Assert.NotNull(row.ProviderUsage); Assert.Empty(queue);
        Read(row,"upload=1;download=2;total=3",1); Assert.Single(queue);
        queue.Dequeue()(); Assert.Equal(1,calls);
    }

    [Fact]
    public void NonQuotaPropertyChangesDoNotQueueAndVisibilityReconciliationIsIdempotent()
    {
        var row=Profile("a","A");var queue=new Queue<Action>();int calls=0;
        using var observer=new SubscriptionQuotaSortObserver(a=>{queue.Enqueue(a);return true;},()=>calls++);
        observer.Reconcile(new[]{row,row},true); observer.Reconcile(new[]{row},true);
        row.PublishDisplayName("B"); row.ReportRefresh(ProfileRefreshResult.Unchanged); Assert.Empty(queue);
        Read(row,null); Assert.Single(queue); queue.Dequeue()(); Assert.Equal(1,calls);
        Read(row,null); Assert.Empty(queue);
        observer.Reconcile(new[]{row},false); row.RefreshLanguage(); Assert.Empty(queue);
    }

    [Fact]
    public void ReprojectionBindingFailureDoesNotPoisonFutureNotifications()
    {
        var row=Profile("a","A");var queue=new Queue<Action>();int calls=0;
        using var observer=new SubscriptionQuotaSortObserver(a=>{queue.Enqueue(a);return true;},
            ()=>{if(++calls==1)throw new COMException();});
        observer.Reconcile(new[]{row},true);
        Read(row,null); queue.Dequeue()(); Assert.Equal(1,calls);
        Read(row,null,1); queue.Dequeue()(); Assert.Equal(2,calls);
    }
}
