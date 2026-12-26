using System.Net;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class RemoteSubscriptionEncodingTests
{
    private const string Bad = "https://encoding-fixture.invalid/bad";
    private const string Good = "https://encoding-fixture.invalid/good";
    private const string GoodYaml = "proxies: [{name: 東京, type: http, server: example.com, port: 443}]";
    private const string ChildYaml = "proxy-providers: {child: {type: http, url: 'https://encoding-fixture.invalid/child'}}";
    private const string OldYaml = "proxies: [{name: old, type: http, server: example.com, port: 443}]";

    private sealed class Reply(bool nested) : HttpMessageHandler
    {
        internal List<string> Requests { get; } = [];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            Assert.Equal(HttpMethod.Get, request.Method);
            Assert.Equal("encoding-fixture.invalid", request.RequestUri!.Host);
            string path = request.RequestUri.AbsolutePath;
            Requests.Add(path);
            byte[] body = path switch
            {
                "/bad" when nested => Encoding.UTF8.GetBytes(ChildYaml),
                "/bad" or "/child" => [0xC3, 0x28],
                "/good" => [0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(GoodYaml)],
                _ => throw new InvalidOperationException("Unexpected synthetic request")
            };
            var response = new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent(body) };
            return Task.FromResult(response);
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task MalformedProviderUtf8IsAClassifiedSafeImportError(bool nested)
    {
        using var handler = new Reply(nested);
        using var http = new HttpClient(handler);
        using var importer = new SubscriptionImporter(http, (_, _) => throw new InvalidOperationException("Unexpected DNS"));
        var error = await Assert.ThrowsAsync<InvalidDataException>(() =>
            importer.ImportUrlAsync("fixture", Bad + "?token=synthetic-fixture"));
        Assert.Contains(error.Message, new[]
        {
            "订阅文本不是有效的 UTF-8 编码。",
            "Subscription text is not valid UTF-8."
        });
        Assert.Null(error.InnerException);
        Assert.DoesNotContain("synthetic-fixture", error.Message);
        Assert.DoesNotContain("encoding-fixture.invalid", error.Message);
        Assert.Equal(nested ? ["/bad", "/child"] : new[] { "/bad" }, handler.Requests);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task MalformedProviderDoesNotAbortIndependentBatchOrReplaceOldRecord(bool nested)
    {
        using var handler = new Reply(nested);
        using var http = new HttpClient(handler);
        using var importer = new SubscriptionImporter(http, (_, _) => throw new InvalidOperationException("Unexpected DNS"));
        var bad = importer.ImportText("bad", Bad, OldYaml);
        var good = importer.ImportText("good", Good, OldYaml);
        string original = JsonSerializer.Serialize(bad);
        var completed = new List<SubscriptionRecord>();
        var reports = new List<(string id, ProfileRefreshResult result)>();
        await ProfileRefresh.RunBatchAsync([bad, good], async (record, token) =>
        {
            var candidate = await importer.ImportUrlAsync(record.Name, record.Source, token);
            completed.Add(candidate);
            return ProfileRefreshResult.Updated;
        }, (record, result) => reports.Add((record.Id, result)), default);

        Assert.Equal([(bad.Id, ProfileRefreshResult.InvalidProfile), (good.Id, ProfileRefreshResult.Updated)], reports);
        Assert.Equal(original, JsonSerializer.Serialize(bad));
        var updated = Assert.Single(completed);
        Assert.Equal(good.Id, updated.Id);
        Assert.Equal("東京", Assert.Single(updated.Nodes).RawName);
        Assert.Equal(nested ? ["/bad", "/child", "/good"] : new[] { "/bad", "/good" }, handler.Requests);
    }

    [Fact]
    public async Task ValidBomUtf8AndMultibyteNodeNameRemainSupported()
    {
        using var handler = new Reply(false);
        using var http = new HttpClient(handler);
        using var importer = new SubscriptionImporter(http, (_, _) => throw new InvalidOperationException("Unexpected DNS"));
        var imported = await importer.ImportUrlAsync("good", Good);
        Assert.Equal("東京", Assert.Single(imported.Nodes).RawName);
        Assert.Equal(new[] { "/good" }, handler.Requests);
    }
}
