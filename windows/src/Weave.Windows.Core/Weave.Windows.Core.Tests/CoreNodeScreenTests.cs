namespace Weave.Windows.Core.Tests;

public sealed class CoreNodeScreenTests : IAsyncLifetime
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), "weave-screen-" + Guid.NewGuid().ToString("N"));
    private const string Good = "{name: good, type: ss, server: 192.0.2.1, port: 443, cipher: aes-128-gcm, password: pw}";
    private const string BadCipher = "{name: bad cipher, type: ss, server: 192.0.2.1, port: 443, cipher: future, password: pw}";
    private const string BadKey = "{name: bad key, type: vless, server: 192.0.2.1, port: 443, uuid: 00000000-0000-4000-8000-000000000001, tls: true, reality-opts: {public-key: zz}}";
    public Task InitializeAsync() => Task.CompletedTask;
    public Task DisposeAsync() => NativeSessionCleanup.DeleteAsync(_folder);

    private static SubscriptionRecord Import(string name, params string[] nodes)
    {
        using var importer = new SubscriptionImporter();
        return importer.ImportText(name, "inline://" + name, "proxies:\n" + string.Concat(nodes.Select(node => "- " + node + "\n")));
    }

    private Task<ScreenedConnection> Screen(SubscriptionRecord[] records, WindowsAppRoute[] routes, string? node = null, string? executable = null,
        WindowsNetworkOptions? options = null) => new CoreNodeScreen().ApplyAsync(executable, () => RuntimeSession.Reserve(_folder),
            records, routes, records[0].Id, node, options ?? new() { EnableTun = false }, default);

    private static WindowsAppRoute Route(string exe, RouteTarget target) => new() { ProcessName = exe, DisplayName = exe, Target = target };

    // One refused node empties the whole group in the core, so before this check the connection timed out.
    [Fact]
    public async Task ARefusedNodeIsLeftOutAndTheRestConnects()
    {
        if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
        var main = Import("main", BadCipher, Good, BadKey);
        var other = Import("other", BadKey);
        var screened = await Screen([main, other],
        [
            Route("kept.exe", RouteTarget.Fixed(main.Id, main.Nodes[1].Id)), Route("gone.exe", RouteTarget.Fixed(main.Id, main.Nodes[2].Id)),
            Route("empty.exe", RouteTarget.Automatic(other.Id)), Route("direct.exe", RouteTarget.Direct()),
        ], executable: executable);
        Assert.Equal(["bad cipher", "bad key", "bad key"], screened.ExcludedNodes);
        Assert.Equal([RouteKind.FixedNode, RouteKind.Block, RouteKind.Block, RouteKind.Direct], screened.Routes.Select(route => route.Target.Kind));
        var used = Assert.Single(screened.Subscriptions);
        Assert.Equal(main.Nodes[1].Id, Assert.Single(used.Nodes).Id);
        Assert.False(Directory.Exists(_folder) && Directory.EnumerateDirectories(_folder).Any(), "The checked file holds credentials and must not stay.");

        var session = Path.Combine(_folder, "session");
        var bundle = new MihomoConfigBuilder().Build(screened.Subscriptions, screened.Routes, main.Id, null, new() { EnableTun = false }, session);
        await using var core = new MihomoProcess(executable);
        await core.StartAsync(bundle);
        Assert.True(core.IsReady);
        await core.StopAsync();
        Assert.Equal(3, screened.SavedCounts(bundle.ProviderNodeCounts)["provider-" + main.Id]);
    }

    [Fact]
    public async Task ARefusedChosenNodeIsNamedInsteadOfReplaced()
    {
        if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
        var main = Import("main", Good, BadCipher);
        var error = await Assert.ThrowsAsync<InvalidDataException>(() => Screen([main], [], main.Nodes[1].Id, executable));
        Assert.Contains("bad cipher", error.Message);
        var empty = Import("empty", BadCipher);
        Assert.Contains("empty", (await Assert.ThrowsAsync<InvalidDataException>(() => Screen([empty], [], null, executable))).Message);
    }

    // Records saved by older versions were never pruned, and refused every connection because of one unknown option.
    [Fact]
    public async Task ASavedRecordWithUnknownOptionsConnectsAgain()
    {
        var saved = new SubscriptionRecord
        {
            Id = "saved", Name = "saved", Source = "inline://saved", Payload = "",
            ProviderYaml = "proxies:\n- {name: one, type: tuic, server: a.example, port: 443, udp: true}\n- {name: two, type: http, server: a.example, port: 443, dialer-proxy: one}\n",
            Nodes = [new() { Id = "1", Name = "one", RawName = "one", Protocol = "tuic" }, new() { Id = "2", Name = "two", RawName = "two", Protocol = "http" }],
        };
        Assert.Throws<InvalidDataException>(() => ProxyProviderSecurity.Validate(saved));
        var screened = await Screen([saved], []);
        Assert.Equal(["two"], screened.ExcludedNodes);
        ProxyProviderSecurity.Validate(Assert.Single(screened.Subscriptions));
    }

    [Fact]
    public async Task AnUntouchedLibraryKeepsItsExactRecords()
    {
        var main = Import("main", Good);
        var records = new[] { main, Import("unused", BadCipher) };
        var screened = await Screen(records, []);
        Assert.Same(records, screened.Subscriptions);
        Assert.Null(screened.Notice);
    }
}
