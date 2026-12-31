namespace Weave.Windows.Core.Tests;

public sealed class CoreScreenEvidenceTests : IAsyncLifetime
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), "weave-screen-evidence-" + Guid.NewGuid().ToString("N"));
    public Task InitializeAsync() => Task.CompletedTask;
    public Task DisposeAsync() => NativeSessionCleanup.DeleteAsync(_folder);

    private static SubscriptionRecord Profile()
    {
        using var importer = new SubscriptionImporter();
        return importer.ImportText("proof", "inline://proof",
            "proxies:\n- {name: first, type: ss, server: 192.0.2.1, port: 443, cipher: aes-128-gcm, password: synthetic}\n" +
            "- {name: second, type: ss, server: 192.0.2.2, port: 443, cipher: aes-128-gcm, password: synthetic}\n");
    }

    private Task<ScreenedConnection> Screen(CoreNodeScreen screen, SubscriptionRecord p) =>
        screen.ApplyAsync("synthetic-closed-adapter", () => RuntimeSession.Reserve(_folder),
            [p], [], p.Id, null, new() { EnableTun = false }, default);

    [Theory]
    [InlineData(null)]
    [InlineData("configuration unavailable")]
    [InlineData("proxy 9999999999999999999999999999999: invalid")]
    [InlineData("proxy 99: invalid")]
    public async Task InconclusiveCheckIsNotReusedAsValidated(string? output)
    {
        var p = Profile();
        int calls = 0;
        var screen = new CoreNodeScreen
        {
            TestCheckAsync = (_, _, _, _) => Task.FromResult(++calls switch
            {
                1 => new CoreNodeScreen.CheckResult(false, output),
                2 => new(false, "proxy 0: unsupported"),
                _ => new(true, null),
            })
        };
        var before = await Screen(screen, p);
        Assert.Empty(before.ExcludedNodes);
        Assert.Equal(1, calls);
        var recovered = await Screen(screen, p);
        Assert.Equal(["first"], recovered.ExcludedNodes);
        Assert.Equal("second", Assert.Single(Assert.Single(recovered.Subscriptions).Nodes).RawName);
        Assert.Equal(3, calls);
        var reused = await Screen(screen, p);
        Assert.Equal(["first"], reused.ExcludedNodes);
        Assert.Equal(3, calls);
        Assert.Empty(Directory.EnumerateFileSystemEntries(_folder));
    }

    [Fact]
    public async Task PartialRejectionCannotBecomeCompleteEvidence()
    {
        var p = Profile();
        int calls = 0;
        var screen = new CoreNodeScreen
        {
            TestCheckAsync = (_, _, _, _) => Task.FromResult(++calls switch
            {
                1 => new CoreNodeScreen.CheckResult(false, "proxy 0: unsupported"),
                2 => new(false, null),
                _ => new(true, null),
            })
        };
        Assert.Equal(["first"], (await Screen(screen, p)).ExcludedNodes);
        // The next actual successful check may legitimately see both nodes.
        Assert.Empty((await Screen(screen, p)).ExcludedNodes);
        Assert.Empty((await Screen(screen, p)).ExcludedNodes);
        Assert.Equal(3, calls);
    }
}
