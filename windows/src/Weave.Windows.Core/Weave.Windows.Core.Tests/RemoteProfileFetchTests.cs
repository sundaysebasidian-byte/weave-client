using System.Collections.ObjectModel;
using System.Net;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class RemoteProfileFetchTests
{
    private const string First = "https://retry-boundary.invalid/first";
    private const string Second = "https://retry-boundary.invalid/second";
    private const string OldYaml = "proxies: [{name: old, type: http, server: example.com, port: 443}]";
    private const string NewYaml = "proxies: [{name: 東京, type: http, server: example.com, port: 8443}]";
    private const string NestedYaml = "proxy-providers: {child: {type: http, url: 'https://retry-boundary.invalid/child'}}";

    // Synthetic in-memory transport only. Unexpected destinations or DNS fail
    // without contacting a real host. No user records, URL tokens or credentials.
    private sealed class Reply(Func<string, CancellationToken, Task<HttpResponseMessage>> respond) : HttpMessageHandler
    {
        internal List<string> Requests { get; } = [];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            Assert.Equal(HttpMethod.Get, request.Method);
            Assert.Equal("https", request.RequestUri!.Scheme);
            Assert.Equal("retry-boundary.invalid", request.RequestUri.Host);
            string path = request.RequestUri.AbsolutePath;
            Assert.Contains(path, new[] { "/first", "/second", "/child" });
            Requests.Add(path);
            return respond(path, token);
        }
    }

    private static SubscriptionImporter MakeImporter(HttpClient http) =>
        new(http, (_, _) => throw new InvalidOperationException("Unexpected test DNS"));
    private static Task<HttpResponseMessage> Bytes(byte[] body) =>
        Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent(body) });
    private static Task<HttpResponseMessage> Good() => Bytes(Encoding.UTF8.GetBytes(NewYaml));
    private static SubscriptionRecord Submitted(SubscriptionImporter importer, string source = First) =>
        importer.ImportText("fixture", source, OldYaml);
    private static Exception Fault(string kind) => kind switch
    {
        "http" => new HttpRequestException("synthetic private marker"),
        "invalid" => new InvalidDataException("synthetic private marker"),
        "timeout" => new TaskCanceledException("synthetic private marker"),
        _ => throw new ArgumentOutOfRangeException(nameof(kind)),
    };

    [Theory]
    [InlineData("http", ProfileRefreshResult.Offline)]
    [InlineData("invalid", ProfileRefreshResult.InvalidProfile)]
    [InlineData("timeout", ProfileRefreshResult.TimedOut)]
    public async Task DirectImporterFaultsAreTypedWithoutCandidateOrRawException(string kind, ProfileRefreshResult expected)
    {
        using var handler = new Reply((_, _) => throw Fault(kind));
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var source = Submitted(importer);
        string original = JsonSerializer.Serialize(source);
        var result = await RemoteProfileFetch.FetchAsync(importer, source, default);
        Assert.Equal(expected, result.OutcomeWithoutReview);
        Assert.Null(result.Candidate);
        Assert.DoesNotContain("synthetic private marker", result.ToString());
        Assert.Equal(original, JsonSerializer.Serialize(source));
        Assert.Equal(new[] { "/first" }, handler.Requests);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task ActualMalformedUtf8TopOrChildIsClassifiedAtFetchBoundary(bool nested)
    {
        using var handler = new Reply((path, _) => nested && path == "/first"
            ? Bytes(Encoding.UTF8.GetBytes(NestedYaml)) : Bytes([0xC3, 0x28]));
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var source = Submitted(importer);
        string original = JsonSerializer.Serialize(source);
        var result = await RemoteProfileFetch.FetchAsync(importer, source, default);
        Assert.Equal(ProfileRefreshResult.InvalidProfile, result.OutcomeWithoutReview);
        Assert.Null(result.Candidate);
        Assert.Equal(original, JsonSerializer.Serialize(source));
        Assert.Equal(nested ? new[] { "/first", "/child" } : new[] { "/first" }, handler.Requests);
    }

    [Fact]
    public async Task ValidRemoteCandidateIsNotAnAcknowledgedUpdateBeforeReview()
    {
        using var handler = new Reply((_, _) => Good());
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var source = Submitted(importer);
        string original = JsonSerializer.Serialize(source);
        var result = await RemoteProfileFetch.FetchAsync(importer, source, default);
        Assert.Null(result.OutcomeWithoutReview);
        var candidate = Assert.IsType<SubscriptionRecord>(result.Candidate);
        Assert.Equal(source.Id, candidate.Id);
        Assert.Equal("東京", Assert.Single(candidate.Nodes).RawName);
        Assert.NotSame(source, candidate);
        Assert.Equal(original, JsonSerializer.Serialize(source));
        Assert.Equal(new[] { "/first" }, handler.Requests);
    }

    [Fact]
    public async Task LocalRecordHasNoRemoteOrFileAccess()
    {
        using var handler = new Reply((_, _) => throw new InvalidOperationException("Unexpected request"));
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var source = Submitted(importer, "file:///synthetic-not-read.yaml");
        var result = await RemoteProfileFetch.FetchAsync(importer, source, default);
        Assert.Equal(ProfileRefreshResult.LocalFile, result.OutcomeWithoutReview);
        Assert.Null(result.Candidate);
        Assert.Empty(handler.Requests);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task CallerCancellationBeforeStartTakesPrecedenceEvenForLocal(bool local)
    {
        using var handler = new Reply((_, _) => throw new InvalidOperationException("Unexpected request"));
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var source = Submitted(importer, local ? "file:///synthetic-not-read.yaml" : First);
        using var caller = new CancellationTokenSource();
        caller.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            RemoteProfileFetch.FetchAsync(importer, source, caller.Token));
        Assert.Empty(handler.Requests);
    }

    [Theory]
    [InlineData("http")]
    [InlineData("invalid")]
    [InlineData("timeout")]
    [InlineData("valid")]
    public async Task CallerCancellationDuringFetchIsNeverAReceipt(string response)
    {
        using var caller = new CancellationTokenSource();
        using var handler = new Reply((_, _) =>
        {
            caller.Cancel();
            return response == "valid" ? Good() : throw Fault(response);
        });
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var source = Submitted(importer);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            RemoteProfileFetch.FetchAsync(importer, source, caller.Token));
        Assert.Equal(new[] { "/first" }, handler.Requests);
    }

    [Fact]
    public async Task UnexpectedImporterExceptionDoesNotBecomeARetryableReceipt()
    {
        var injected = new InvalidOperationException("unexpected synthetic fault");
        using var handler = new Reply((_, _) => throw injected);
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            RemoteProfileFetch.FetchAsync(importer, Submitted(importer), default));
        Assert.Same(injected, error);
        Assert.Equal(new[] { "/first" }, handler.Requests);
    }

    // This is an explicit CORE TEST FIXTURE for the future consumer boundary,
    // not the current MainWindow implementation. Actual storage and observer
    // are exercised below, but no WinUI/model integration claim is made.
    private static async Task FixtureBatchAsync(SubscriptionImporter importer,
        IReadOnlyList<SubscriptionRecord> rows,
        Func<SubscriptionRecord, SubscriptionRecord, Task<ProfileRefreshResult>> reviewCommitPublish,
        Action<SubscriptionRecord, ProfileRefreshResult> report, CancellationToken token)
    {
        foreach (var row in rows)
        {
            token.ThrowIfCancellationRequested();
            var fetched = await RemoteProfileFetch.FetchAsync(importer, row, token);
            var outcome = fetched.OutcomeWithoutReview ?? await reviewCommitPublish(row,
                fetched.Candidate ?? throw new InvalidOperationException("Missing fetched candidate."));
            token.ThrowIfCancellationRequested();
            report(row, outcome);
        }
    }

    [Fact]
    public async Task GenuineRemoteFailureContinuesToIndependentValidProfileInFixture()
    {
        using var handler = new Reply((path, _) => path == "/first" ? throw Fault("invalid") : Good());
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var rows = new[] { Submitted(importer), Submitted(importer, Second) };
        var reviews = new List<string>();
        var reports = new List<(string Id, ProfileRefreshResult Outcome)>();
        await FixtureBatchAsync(importer, rows, (submitted, candidate) =>
        {
            Assert.Equal(submitted.Id, candidate.Id);
            reviews.Add(submitted.Id);
            return Task.FromResult(ProfileRefreshResult.Declined);
        }, (submitted, outcome) => reports.Add((submitted.Id, outcome)), default);
        Assert.Equal(new[] { rows[1].Id }, reviews);
        Assert.Equal(new[] { (rows[0].Id, ProfileRefreshResult.InvalidProfile), (rows[1].Id, ProfileRefreshResult.Declined) }, reports);
        Assert.Equal(new[] { "/first", "/second" }, handler.Requests);
    }

    // A copying protector is intentionally synthetic, not production DPAPI. It
    // permits actual AtomicFile-backed vault commit/readback and narrow injected
    // storage failures with equal exception types, without touching real data.
    private sealed class TestProtector : ISecretProtector
    {
        internal Exception? PendingFault;
        internal int ProtectCallsBeforeFault;
        public byte[] Protect(byte[] plaintext)
        {
            if (PendingFault is { } fault && ProtectCallsBeforeFault-- == 0)
            {
                PendingFault = null;
                throw fault;
            }
            return plaintext.ToArray();
        }
        public byte[] Unprotect(byte[] ciphertext) => ciphertext.ToArray();
    }

    [Theory]
    [InlineData("review", "http")]
    [InlineData("review", "invalid")]
    [InlineData("review", "timeout")]
    [InlineData("storage", "http")]
    [InlineData("storage", "invalid")]
    [InlineData("storage", "timeout")]
    [InlineData("publication", "http")]
    [InlineData("publication", "invalid")]
    [InlineData("publication", "timeout")]
    public async Task SameExceptionOutsideFetchNeverReportsRemoteFailureInFixture(string phase, string kind)
    {
        using var handler = new Reply((_, _) => Good());
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        var root = Path.Combine(Path.GetTempPath(), "weave-retry-boundary-" + Guid.NewGuid().ToString("N"));
        var file = Path.Combine(root, "subscriptions.bin");
        var protector = new TestProtector();
        var vault = new SubscriptionVault(file, protector);
        var fault = Fault(kind);
        try
        {
            vault.Upsert(Submitted(importer));
            vault.Upsert(Submitted(importer, Second));
            byte[] original = File.ReadAllBytes(file);
            var rows = vault.List().ToArray();
            var visible = new ObservableCollection<SubscriptionRecord>(rows);
            visible.CollectionChanged += (_, _) => throw fault;
            int commits = 0, reviewCalls = 0, reports = 0;
            var error = await Assert.ThrowsAnyAsync<Exception>(() => FixtureBatchAsync(importer, rows,
                (submitted, candidate) =>
                {
                    reviewCalls++;
                    if (phase == "review") throw fault;
                    if (phase == "storage")
                    {
                        // First Protect prepares prior review undo; second Protect
                        // is the actual new store write. Throw before AtomicFile.
                        protector.PendingFault = fault;
                        protector.ProtectCallsBeforeFault = 1;
                    }
                    vault.ReplaceReviewed(submitted, candidate);
                    commits++;
                    // Actual collection observer after acknowledged durable write.
                    visible[0] = candidate;
                    return Task.FromResult(ProfileRefreshResult.Updated);
                }, (_, _) => reports++, default));
            Assert.Same(fault, error);
            Assert.Equal(1, reviewCalls);
            Assert.Equal(0, reports);
            Assert.Equal(new[] { "/first" }, handler.Requests);
            var readback = vault.List();
            Assert.Equal(2, readback.Count);
            Assert.Equal(rows[1].ProviderYaml, readback[1].ProviderYaml);
            Assert.Equal(rows[0].Id, readback[0].Id);
            if (phase == "publication")
            {
                Assert.Equal(1, commits);
                Assert.False(original.SequenceEqual(File.ReadAllBytes(file)));
                Assert.Equal("東京", Assert.Single(readback[0].Nodes).RawName);
            }
            else
            {
                Assert.Equal(0, commits);
                Assert.Equal(original, File.ReadAllBytes(file));
                Assert.Equal("old", Assert.Single(readback[0].Nodes).RawName);
            }
        }
        finally
        {
            if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
        }
    }

    [Fact]
    public async Task CallerCancellationAfterActualVaultCommitBeforeReportIsUnknownNotFailureInFixture()
    {
        using var handler = new Reply((_, _) => Good());
        using var http = new HttpClient(handler);
        using var importer = MakeImporter(http);
        using var caller = new CancellationTokenSource();
        var root = Path.Combine(Path.GetTempPath(), "weave-retry-boundary-" + Guid.NewGuid().ToString("N"));
        var vault = new SubscriptionVault(Path.Combine(root, "subscriptions.bin"), new TestProtector());
        try
        {
            vault.Upsert(Submitted(importer));
            vault.Upsert(Submitted(importer, Second));
            var rows = vault.List();
            int commits = 0, reports = 0;
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => FixtureBatchAsync(importer, rows,
                (submitted, candidate) =>
                {
                    vault.ReplaceReviewed(submitted, candidate);
                    commits++;
                    caller.Cancel();
                    return Task.FromResult(ProfileRefreshResult.Updated);
                }, (_, _) => reports++, caller.Token));
            Assert.Equal(1, commits);
            Assert.Equal(0, reports);
            Assert.Equal(new[] { "/first" }, handler.Requests);
            var reread = vault.List();
            Assert.Equal("東京", Assert.Single(reread[0].Nodes).RawName);
            Assert.Equal("old", Assert.Single(reread[1].Nodes).RawName);
        }
        finally
        {
            if (Directory.Exists(root)) Directory.Delete(root, recursive: true);
        }
    }
}
