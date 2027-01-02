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
    [Fact]
    public async Task AcceptedPrunedBytesAreTheExactCheckedAndReturnedConfig()
    {
        var original = Profile();
        // An older saved provider can carry an ignored option that the importer
        // would already drop today. No node is rejected, but the YAML must change.
        var saved = new SubscriptionRecord
        {
            Id = original.Id, Name = original.Name, Source = original.Source, Payload = original.Payload,
            ProviderYaml = "proxies:\n- {name: first, type: ss, server: 192.0.2.1, port: 443, cipher: aes-128-gcm, password: synthetic, ignored-fixture: text}\n" +
                "- {name: second, type: ss, server: 192.0.2.2, port: 443, cipher: aes-128-gcm, password: synthetic}\n",
            Nodes = original.Nodes, UpdatedAt = original.UpdatedAt,
        };
        Assert.Throws<InvalidDataException>(() => ProxyProviderSecurity.Validate(saved));
        var checkedConfigs = new List<string>();
        var screen = new CoreNodeScreen
        {
            TestCheckAsync = async (_, _, path, token) =>
            {
                checkedConfigs.Add(await File.ReadAllTextAsync(path, token));
                return new CoreNodeScreen.CheckResult(true, null);
            }
        };
        var first = await Screen(screen, saved);
        var used = Assert.Single(first.Subscriptions);
        Assert.NotSame(saved, used);
        Assert.Empty(first.ExcludedNodes);
        Assert.Equal(saved.Nodes.Select(node => node.Id), used.Nodes.Select(node => node.Id));
        Assert.Equal(Assert.Single(checkedConfigs), used.ProviderYaml);
        Assert.DoesNotContain("ignored-fixture", used.ProviderYaml);
        Assert.Contains("ignored-fixture", saved.ProviderYaml);
        ProxyProviderSecurity.Validate(used);
        var cached = await Screen(screen, saved);
        Assert.Equal(used.ProviderYaml, Assert.Single(cached.Subscriptions).ProviderYaml);
        Assert.Single(checkedConfigs);
        Assert.Empty(Directory.EnumerateFileSystemEntries(_folder));
    }

    [Fact]
    public async Task UntouchedAcceptedRecordAndRefusedSuffixRetainExactBytes()
    {
        var p = Profile();
        var accepted = new CoreNodeScreen
        {
            TestCheckAsync = (_, _, _, _) => Task.FromResult(new CoreNodeScreen.CheckResult(true, null))
        };
        Assert.Same(p, Assert.Single((await Screen(accepted, p)).Subscriptions));

        var checkedConfigs = new List<string>();
        var refused = new CoreNodeScreen
        {
            TestCheckAsync = async (_, _, path, token) =>
            {
                checkedConfigs.Add(await File.ReadAllTextAsync(path, token));
                return checkedConfigs.Count == 1
                    ? new CoreNodeScreen.CheckResult(false, "proxy 0: unsupported")
                    : new CoreNodeScreen.CheckResult(true, null);
            }
        };
        var first = await Screen(refused, p);
        Assert.Equal(["first"], first.ExcludedNodes);
        Assert.Equal(2, checkedConfigs.Count);
        Assert.Contains("first", checkedConfigs[0]);
        Assert.Contains("second", checkedConfigs[0]);
        Assert.DoesNotContain("first", checkedConfigs[1]);
        Assert.Equal(checkedConfigs[1], Assert.Single(first.Subscriptions).ProviderYaml);
        Assert.Equal(["first"], (await Screen(refused, p)).ExcludedNodes);
        Assert.Equal(2, checkedConfigs.Count);
        Assert.Empty(Directory.EnumerateFileSystemEntries(_folder));
    }

}
