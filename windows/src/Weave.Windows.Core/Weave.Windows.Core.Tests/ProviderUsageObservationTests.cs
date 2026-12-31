using System.Net;
using System.Text;
using System.Text.Json;
using Weave.Windows.Core;

namespace Weave.Windows.Core.Tests;

public sealed class ProviderUsageObservationTests
{
    private const string Root = "https://fixture.invalid/sub";
    private const string Header = "upload=100; download=200; total=1000; expire=1893456000";
    private const string Payload = "proxies:\n  - {name: sample, type: http, server: proxy.example.com, port: 8080}\n";
    private const string Nested = "proxy-providers:\n  sample:\n    type: http\n    url: https://fixture.invalid/nested\n";
    private static readonly DateTimeOffset Now = DateTimeOffset.FromUnixTimeSeconds(1800000000);

    [Fact]
    public async Task ExistingRootGetReportsUsageWithoutAnyNewRequest()
    {
        using var handler = new ClosedHandler((_, _, _) => Response(Payload, Header));
        using var client = new HttpClient(handler);
        using var importer = new SubscriptionImporter(client);
        var before = DateTimeOffset.UtcNow;
        var record = await importer.ImportUrlAsync("Fixture", Root);
        var after = DateTimeOffset.UtcNow;
        Assert.Equal(new[] { "/sub" }, handler.Paths);
        Assert.Single(record.Nodes);
        var reading = Assert.IsType<ProviderUsageRead>(record.ProviderUsage);
        var report = Assert.IsType<ProviderUsageObservation>(reading.Observation);
        Assert.InRange(reading.ReceivedAtUtc, before, after);
        Assert.Equal(reading.ReceivedAtUtc, report.ReceivedAtUtc);
        Assert.Equal(300UL, report.UsedBytes);
        Assert.Equal(1000L, report.TotalBytes);
        Assert.Equal(700UL, report.RemainingBytes);
        Assert.Equal(1893456000L, report.ExpiresAtUtc?.ToUnixTimeSeconds());
        Assert.Equal(Root, record.Source);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task RedirectAndNestedProviderHeadersNeverReplaceRootObservation(bool rootHasHeader)
    {
        using var handler = new ClosedHandler((path, _, _) =>
        {
            if (path == "/sub")
            {
                var redirect = Response("", "upload=901;download=902;total=999", HttpStatusCode.Found);
                redirect.Headers.Location = new Uri("https://fixture.invalid/final");
                return redirect;
            }
            return path switch
            {
                "/final" => Response(Nested, rootHasHeader ? Header : null),
                "/nested" => Response(Payload, "upload=801;download=802;total=999"),
                _ => throw new InvalidOperationException(),
            };
        });
        using var client = new HttpClient(handler);
        using var importer = new SubscriptionImporter(client);
        var record = await importer.ImportUrlAsync("Fixture", Root);
        Assert.Equal(new[] { "/sub", "/final", "/nested" }, handler.Paths);
        Assert.Single(record.Nodes);
        var read = Assert.IsType<ProviderUsageRead>(record.ProviderUsage);
        if (rootHasHeader) Assert.Equal(300UL, read.Observation!.UsedBytes);
        else Assert.Null(read.Observation);
        Assert.Equal(Root, record.Source);
    }

    [Theory]
    [InlineData(206)]
    [InlineData(403)]
    public async Task HttpFailureCannotPublishUsageOrRecord(int status)
    {
        using var handler = new ClosedHandler((_, _, _) => Response(Payload, Header, (HttpStatusCode)status));
        using var client = new HttpClient(handler);
        using var importer = new SubscriptionImporter(client);
        await Assert.ThrowsAsync<SubscriptionHttpFailureException>(() => importer.ImportUrlAsync("Fixture", Root));
        Assert.Single(handler.Paths);
    }

    [Fact]
    public async Task InvalidUtf8AndCanceledReadCannotPublishRecord()
    {
        using var invalid = new ClosedHandler((_, _, _) =>
        {
            var r = new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent([0xff]) };
            r.Headers.TryAddWithoutValidation("subscription-userinfo", Header);
            return r;
        });
        using var badClient = new HttpClient(invalid);
        using var badImporter = new SubscriptionImporter(badClient);
        await Assert.ThrowsAsync<InvalidDataException>(() => badImporter.ImportUrlAsync("Fixture", Root));
        Assert.Single(invalid.Paths);
        using var cancel = new CancellationTokenSource();
        using var canceledHandler = new ClosedHandler((_, _, _) => { cancel.Cancel(); return Response(Payload, Header); });
        using var cancelClient = new HttpClient(canceledHandler);
        using var cancelImporter = new SubscriptionImporter(cancelClient);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => cancelImporter.ImportUrlAsync("Fixture", Root, cancel.Token));
        Assert.Single(canceledHandler.Paths);
    }

    [Fact]
    public async Task MissingOrMultipleHeadersRemainUnknownOnValidSubscription()
    {
        using var handler = new ClosedHandler((_, count, _) =>
        {
            var r = Response(Payload, count == 1 ? null : Header);
            if (count == 2) r.Headers.TryAddWithoutValidation("subscription-userinfo", "upload=1;download=2;total=3");
            return r;
        });
        using var client = new HttpClient(handler);
        using var importer = new SubscriptionImporter(client);
        for (var i = 0; i < 2; i++)
        {
            var record = await importer.ImportUrlAsync("Fixture", Root);
            Assert.Null(Assert.IsType<ProviderUsageRead>(record.ProviderUsage).Observation);
        }
        Assert.Equal(2, handler.Paths.Count);
    }

    [Theory]
    [InlineData("upload=1;download=2;total=3", 1L, 2L, 3L, 3UL, 0UL)]
    [InlineData("UPLOAD=1e3;Download=2.9;Total=1.2E4", 1000L, 2L, 12000L, 1002UL, 10998UL)]
    [InlineData("upload=9223372036854775807;download=9223372036854775807;total=9223372036854775807", long.MaxValue, long.MaxValue, long.MaxValue, 18446744073709551614UL, 0UL)]
    [InlineData("upload=0;download=0;total=0", 0L, 0L, 0L, 0UL, null)]
    [InlineData("upload=10;download=11", 10L, 11L, null, 21UL, null)]
    [InlineData("upload=1e-20;download=0;total=100", 0L, 0L, 100L, 0UL, 100UL)]
    public void CompleteNonnegativeCountersNeverOverflowOrInventQuota(string value, long up, long down, long? total, ulong used, ulong? remaining)
    {
        var v = Assert.IsType<ProviderUsageObservation>(ProviderUsageObservation.Parse(value, Now));
        Assert.Equal(up, v.UploadBytes);
        Assert.Equal(down, v.DownloadBytes);
        Assert.Equal(total, v.TotalBytes);
        Assert.Equal(used, v.UsedBytes);
        Assert.Equal(remaining, v.RemainingBytes);
    }

    [Theory]
    [InlineData("upload=1;total=100")]
    [InlineData("upload=-1;download=0;total=100")]
    [InlineData("upload=1;UPLOAD=2;download=0;total=100")]
    [InlineData("upload=1e99999;download=0;total=100")]
    [InlineData("upload=9223372036854775808;download=0;total=100")]
    [InlineData("upload=1.2.3;download=0;total=100")]
    [InlineData("upload=1e;download=0;total=100")]
    [InlineData("expire=0")]
    [InlineData("other=1")]
    [InlineData("upload=1\n;download=2;total=3")]
    [InlineData("")]
    public void InvalidOrPartialCountersAreUnknownNotFabricatedZero(string value) =>
        Assert.Null(ProviderUsageObservation.Parse(value, Now));

    [Fact]
    public void ExpiryIsIndependentAndBounded()
    {
        Assert.Null(ProviderUsageObservation.Parse(new string('x', 513), Now));
        var exp = Assert.IsType<ProviderUsageObservation>(ProviderUsageObservation.Parse("expire=1893456000", Now));
        Assert.Null(exp.UsedBytes);
        Assert.Equal(1893456000L, exp.ExpiresAtUtc?.ToUnixTimeSeconds());
        var bound = Assert.IsType<ProviderUsageObservation>(ProviderUsageObservation.Parse("upload=1;download=2;total=3;expire=253402300800", Now));
        Assert.Null(bound.ExpiresAtUtc);
        Assert.Equal(3UL, bound.UsedBytes);
        var max = Assert.IsType<ProviderUsageObservation>(ProviderUsageObservation.Parse("expire=253402300799", Now));
        Assert.Equal(253402300799L, max.ExpiresAtUtc?.ToUnixTimeSeconds());
        var end = max.ExpiresAtUtc!.Value;
        var caption = new ProviderUsageRead(Now, max).Caption(true);
        // Positive-offset local calendars may clamp the final UTC second.
        // The displayed instant must use exact UTC fallback in that case.
        if (end.ToLocalTime().ToUniversalTime() != end)
            Assert.Contains("9999-12-31 23:59:59 UTC", caption);
        else
            Assert.Contains("9999-12-31", caption);
    }

    [Fact]
    public void ProviderObservationNeverChangesSerializedProfileOrUndoFingerprint()
    {
        var row = Record(Root);
        var initial = JsonSerializer.SerializeToUtf8Bytes(row);
        var changed = new List<string>();
        row.PropertyChanged += (_, e) => changed.Add(e.PropertyName!);
        row.AcceptProviderUsage(Reading(Header));
        Assert.NotNull(row.ProviderUsage);
        Assert.Equal(initial, JsonSerializer.SerializeToUtf8Bytes(row));
        Assert.Equal(new[] { nameof(row.ProviderUsageCaption), nameof(row.ProviderUsageHelp) }, changed);
        var reopened = JsonSerializer.Deserialize<SubscriptionRecord>(initial)!;
        Assert.Null(reopened.ProviderUsage);
        Assert.True(SubscriptionVault.SameProfile(row, reopened));
        Assert.True(ProfileRefresh.SameContents(row, reopened));
        row.RefreshLanguage();
        Assert.Contains(nameof(row.ProviderUsageCaption), changed);
        Assert.Contains(nameof(row.ProviderUsageHelp), changed);
    }

    [Fact]
    public void OnlyExactRecordSourceCanCopyOrClearACompletedRootObservation()
    {
        var row = Record(Root);
        row.AcceptProviderUsage(Reading(Header));
        var old = row.ProviderUsage;
        var other = Record("https://fixture.invalid/different");
        other.AcceptProviderUsage(Reading("upload=9;download=9;total=9"));
        row.AcceptProviderUsageFrom(other);
        Assert.Same(old, row.ProviderUsage);
        var sameWithoutHeader = Record(Root);
        sameWithoutHeader.AcceptProviderUsage(new ProviderUsageRead(Now.AddMinutes(1), null));
        row.AcceptProviderUsageFrom(sameWithoutHeader);
        Assert.Null(row.ProviderUsage!.Observation);
        row.AcceptProviderUsage(null);
        Assert.Null(row.ProviderUsage);
        var file = Record("file:fixture");
        file.AcceptProviderUsage(Reading(Header));
        Assert.Null(file.ProviderUsage);
        var noActualFetch = Record(Root);
        row.AcceptProviderUsage(Reading(Header));
        old=row.ProviderUsage;
        row.AcceptProviderUsageFrom(noActualFetch);
        Assert.Same(old,row.ProviderUsage);
    }

    [Fact]
    public void ExactIncomingUsageFollowsReviewedIdentityOrIndependentIdOnly()
    {
        var existing = Record(Root, "old");
        existing.AcceptProviderUsage(Reading("upload=4;download=5;total=9"));
        var incoming = Record(Root, "fresh");
        incoming.AcceptProviderUsage(Reading(Header));
        var updated = SubscriptionReconciliation.PreserveNodeIds(existing, incoming);
        Assert.Equal(existing.Id, updated.Id);
        Assert.Equal(existing.Nodes[0].Id, updated.Nodes[0].Id);
        Assert.Same(incoming.ProviderUsage, updated.ProviderUsage);
        Assert.Equal(9UL, existing.ProviderUsage!.Observation!.UsedBytes);
        var conflicting = Record("https://fixture.invalid/conflict", incoming.Nodes[0].Id);
        var independent = DirectProfileImport.IndependentIdentity(incoming, [conflicting]);
        Assert.NotEqual(incoming.Id, independent.Id);
        Assert.Same(incoming.ProviderUsage, independent.ProviderUsage);
        Assert.Equal(incoming.Source, independent.Source);
        var newLocal = Record("file:replacement", "local");
        var replaced = SubscriptionReconciliation.PreserveNodeIds(existing, newLocal);
        Assert.Null(replaced.ProviderUsage); // never reuse previous report after source replacement
    }

    [Fact]
    public void BilingualCaptionAndTooltipKeepExactProviderScopeAndUnsignedSum()
    {
        var max = Reading("upload=9223372036854775807;download=9223372036854775807;total=0;expire=1893456000");
        Assert.Contains("Reported by the provider", max.Description(true));
        Assert.Contains("服务商在上次刷新时报告", max.Description(false));
        Assert.Contains("18,446,744,073,709,551,614 B", max.Description(true));
        Assert.Contains("18,446,744,073,709,551,614 B", max.Description(false));
        Assert.Contains("of —", max.Caption(true));
        Assert.Contains("/ —", max.Caption(false));
        var none = new ProviderUsageRead(Now, null);
        Assert.Contains("reports no quota", none.Caption(true));
        Assert.Contains("未提供", none.Caption(false));
    }

    private static ProviderUsageRead Reading(string header) => new(Now, ProviderUsageObservation.Parse(header, Now));
    private static SubscriptionRecord Record(string source, string node = "n") => new()
    {
        Id = "same-deterministic-id", Name = "Fixture", Source = source, Payload = Payload, ProviderYaml = Payload, UpdatedAt = Now,
        Nodes = [new() { Id = node, Name = "sample", RawName = "sample", Protocol = "http", Index = 0 }],
    };
    private static HttpResponseMessage Response(string body, string? header, HttpStatusCode status = HttpStatusCode.OK)
    {
        var r = new HttpResponseMessage(status) { Content = new StringContent(body, Encoding.UTF8) };
        if (header is not null) r.Headers.TryAddWithoutValidation("subscription-userinfo", header);
        return r;
    }
    private sealed class ClosedHandler(Func<string,int,CancellationToken,HttpResponseMessage> respond) : HttpMessageHandler
    {
        internal List<string> Paths { get; } = [];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            Assert.Equal(HttpMethod.Get, request.Method);
            Assert.Equal("https", request.RequestUri!.Scheme);
            Assert.Equal("fixture.invalid", request.RequestUri.Host);
            Paths.Add(request.RequestUri.AbsolutePath);
            return Task.FromResult(respond(Paths[^1], Paths.Count, token));
        }
    }
}
