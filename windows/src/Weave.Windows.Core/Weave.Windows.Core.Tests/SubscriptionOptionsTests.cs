using System.Net;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionOptionsTests
{
    private sealed class Server(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) => Task.FromResult(answer(request));
    }

    private const string Payload = "ss://YWVzLTEyOC1nY206eA==@a.example:1#Japan 1x\nss://YWVzLTEyOC1nY206eA==@a.example:2#Japan 3x\nss://YWVzLTEyOC1nY206eA==@a.example:3#Remaining 12 GB";

    [Theory]
    [InlineData("HK 2x", 2.0)]
    [InlineData("HK ×1.5", 1.5)]
    [InlineData("香港 0.5倍", 0.5)]
    [InlineData("x3 US", 3.0)]
    [InlineData("US 2x 2x", 2.0)]
    [InlineData("US 2x 3x", null)]
    [InlineData("1080x720 US", null)]
    [InlineData("Linux2x US", null)]
    [InlineData("US 01", null)]
    public void TheNameTellsTheMultiplier(string name, double? expected) => Assert.Equal(expected, SubscriptionOptions.Multiplier(name));

    [Fact]
    public async Task TheUsersChoicesShapeTheDownload()
    {
        string? agent = null;
        using var client = new HttpClient(new Server(request =>
        {
            agent = string.Join(" ", request.Headers.GetValues("User-Agent"));
            return new(HttpStatusCode.OK) { Content = new StringContent(Payload) };
        }));
        using var importer = new SubscriptionImporter(client);
        var plain = await importer.ImportUrlAsync("p", "https://sub.example/a");
        Assert.Equal(3, plain.Nodes.Count);
        Assert.StartsWith("clash.meta/", agent, StringComparison.Ordinal);

        var options = new SubscriptionOptions { UserAgent = "sing-box 1.12.0 (Weave; x)", HiddenWords = "remaining", MaxMultiplier = 2 };
        var record = SubscriptionReconciliation.PreserveNodeIds(plain, await importer.ImportUrlAsync("p", "https://sub.example/a", default, options));
        Assert.Equal("sing-box 1.12.0 (Weave; x)", agent);
        Assert.Equal(["Japan 1x"], record.Nodes.Select(node => node.Name));
        Assert.Equal(plain.Nodes[0].Id, record.Nodes[0].Id);
        Assert.Equal(options, record.Options);
        Assert.All(record.Skipped, item => Assert.Equal(SkipReason.Hidden, item.Reason));
        Assert.False(ProfileRefresh.SameContents(plain, record));

        // A later refresh asks with the same choices.
        var refreshed = await RemoteProfileFetch.FetchAsync(importer, record, default);
        Assert.Single(refreshed.Candidate!.Nodes);
        Assert.True(ProfileRefresh.SameContents(record, SubscriptionReconciliation.PreserveNodeIds(record, refreshed.Candidate)));

        var error = await Assert.ThrowsAsync<InvalidDataException>(() => importer.ImportUrlAsync("p", "https://sub.example/a", default, new() { HiddenWords = "japan, remaining" }));
        Assert.DoesNotContain("Japan", error.Message, StringComparison.OrdinalIgnoreCase);
    }

    [Theory]
    [InlineData(" 剩余，到期\n剩余 ", "剩余, 到期")]
    [InlineData("", "")]
    [InlineData("a\0b", null)]
    public void WordsAreAPlainList(string text, string? expected) => Assert.Equal(expected, SubscriptionOptions.NormalizeWords(text));

    [Fact]
    public void ChoicesAndQuotaSurviveARestart()
    {
        var folder = Directory.CreateTempSubdirectory();
        try
        {
            var record = new SubscriptionRecord { Id = "p", Name = "p", Source = "https://sub.example/a", Payload = "x", ProviderYaml = "x",
                Options = new() { HiddenWords = "a", MaxMultiplier = 1.5, CheckHours = 12, UserAgent = "u" } };
            var vault = new SubscriptionVault(Path.Combine(folder.FullName, "vault"), new Plain());
            vault.Upsert(record);
            var stored = Assert.Single(vault.List());
            Assert.Equal(record.Options, stored.Options);

            record.AcceptProviderUsage(new(DateTimeOffset.UnixEpoch, ProviderUsageObservation.Parse("upload=1; download=2; total=10; expire=1893456000", DateTimeOffset.UnixEpoch)));
            var usage = new ProviderUsageStore(Path.Combine(folder.FullName, "usage"), new Plain());
            usage.Restore([stored]);
            Assert.Null(stored.ProviderUsage);
            usage.Save([record]);
            usage.Restore([stored]);
            Assert.Equal(record.ProviderUsage, stored.ProviderUsage);

            var moved = new SubscriptionRecord { Id = "p", Name = "p", Source = "https://other.example/a", Payload = "x", ProviderYaml = "x" };
            usage.Restore([moved]);
            Assert.Null(moved.ProviderUsage);
        }
        finally { folder.Delete(true); }
    }

    private sealed class Plain : ISecretProtector
    {
        public byte[] Protect(byte[] plaintext) => plaintext.ToArray();
        public byte[] Unprotect(byte[] ciphertext) => ciphertext.ToArray();
    }

    [Fact]
    public void ASubscriptionCanHaveItsOwnInterval()
    {
        SubscriptionRecord Make(string id, int? hours) => new() { Id = id, Name = id, Source = "https://sub.example/" + id, Payload = "x", ProviderYaml = "x", Options = new() { CheckHours = hours } };
        var reviews = new ScheduledSubscriptionReviews();
        reviews.Configure(new(24, true), [Make("a", null), Make("b", 6)], TimeSpan.Zero);
        Assert.Equal(TimeSpan.FromHours(6), reviews.Delay(TimeSpan.Zero));
        Assert.Equal("b", reviews.TryBegin(TimeSpan.FromHours(6), true, SubscriptionCheckNetwork.Unmetered)!.Subject.Id);
    }
}
