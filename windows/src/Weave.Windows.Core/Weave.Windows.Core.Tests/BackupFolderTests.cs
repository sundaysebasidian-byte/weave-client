using System.Net;
using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class BackupFolderTests
{
    private static readonly BackupFolderSettings Settings = new("https://dav.example.com/我的 备份", "me", "pass:word", "12345678", true);

    private sealed class Server(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        internal List<HttpRequestMessage> Requests { get; } = [];
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests.Add(request);
            return Task.FromResult(answer(request));
        }
    }

    [Fact]
    public async Task ListsOnlyBackupsNewestFirst()
    {
        const string xml = """
            <?xml version="1.0"?><d:multistatus xmlns:d="DAV:">
            <d:response><d:href>/%E6%88%91/</d:href></d:response>
            <d:response><d:href>/x/weave-1700000000000-0123456789ab.weavebackup</d:href></d:response>
            <d:response><d:href>https://dav.example.com/x/weave-1800000000000-0123456789ab.weavebackup</d:href></d:response>
            <d:response><d:href>/x/notes.txt</d:href></d:response>
            <d:response><d:href>/x/weave-1900000000000-0123456789ab.weavebackup.tmp</d:href></d:response></d:multistatus>
            """;
        var server = new Server(_ => new(HttpStatusCode.MultiStatus) { Content = new StringContent(xml) });
        using var folder = new BackupFolder(Settings, server);
        var names = await folder.ListAsync(default);
        Assert.Equal(["weave-1800000000000-0123456789ab.weavebackup", "weave-1700000000000-0123456789ab.weavebackup"], names);
        Assert.Equal(DateTimeOffset.FromUnixTimeMilliseconds(1800000000000), BackupFolder.Time(names[0]));
        var request = server.Requests.Single();
        Assert.Equal(("PROPFIND", "1"), (request.Method.Method, request.Headers.GetValues("Depth").Single()));
        Assert.Equal("me:pass:word", Encoding.UTF8.GetString(Convert.FromBase64String(request.Headers.Authorization!.Parameter!)));
    }

    [Fact]
    public async Task UploadsUnderANewNameAndNeverReplaces()
    {
        var server = new Server(_ => new(HttpStatusCode.Created));
        using var folder = new BackupFolder(Settings, server);
        await folder.UploadAsync([1], DateTimeOffset.FromUnixTimeMilliseconds(1700000000000), default);
        var request = server.Requests.Single();
        Assert.Equal((HttpMethod.Put, "*"), (request.Method, request.Headers.IfNoneMatch.Single().Tag));
        Assert.Matches(@"^https://dav\.example\.com/[^/]+/weave-1700000000000-[0-9a-f]{12}\.weavebackup$", request.RequestUri!.AbsoluteUri);
    }

    [Theory]
    [InlineData(HttpStatusCode.Unauthorized)]
    [InlineData(HttpStatusCode.NotFound)]
    [InlineData(HttpStatusCode.Found)]
    [InlineData(HttpStatusCode.InternalServerError)]
    public async Task AFailureIsAMessage(HttpStatusCode status)
    {
        using var folder = new BackupFolder(Settings, new Server(_ => new(status)));
        Assert.DoesNotContain("pass", (await Assert.ThrowsAsync<IOException>(() => folder.ListAsync(default))).Message);
        await Assert.ThrowsAsync<IOException>(() => folder.UploadAsync([1], DateTimeOffset.UtcNow, default));
        await Assert.ThrowsAsync<InvalidDataException>(() => folder.DownloadAsync("../other", default));
    }

    [Theory]
    [InlineData("http://dav.example.com/a/", "12345678")]
    [InlineData("https://me:pw@dav.example.com/a/", "12345678")]
    [InlineData("https://dav.example.com/a/?x=1", "12345678")]
    [InlineData("dav.example.com", "12345678")]
    [InlineData("https://dav.example.com/a/", "short")]
    public void RefusesWhatCannotWorkSafely(string address, string passphrase) =>
        Assert.Throws<InvalidDataException>(() => new BackupFolder(Settings with { Address = address, Passphrase = passphrase }));

    [Fact]
    public async Task AnEntityBombIsNotAListing()
    {
        using var folder = new BackupFolder(Settings, new Server(_ => new(HttpStatusCode.MultiStatus) { Content = new StringContent("<!DOCTYPE x [<!ENTITY a \"b\">]><x>&a;</x>") }));
        await Assert.ThrowsAsync<IOException>(() => folder.ListAsync(default));
    }
}
