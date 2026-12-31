namespace Weave.Windows.Core.Tests;

public sealed class ServiceRoutesTests
{
    private static SubscriptionRecord Subscription(string name, int port)
    {
        using var importer = new SubscriptionImporter();
        return importer.ImportText(name, "inline://" + name, $"proxies: [{{name: a, type: socks5, server: 127.0.0.1, port: {port}}}, {{name: b, type: socks5, server: 127.0.0.1, port: {port + 1}}}]");
    }

    private static WindowsNetworkOptions Options(params ServiceRoute[] routes) => new()
    {
        EnableTun = false, Services = routes,
        NameRulesText = "nas.home = 192.168.1.10, fd00::1\n# office\ncorp.example.com = https://dns.corp.example.com/dns-query\n*.lab.example = udp://10.0.0.1",
    };

    [Fact]
    public async Task GroupsReachTheirExitInTheCoreAndThroughTheService()
    {
        var (main, other) = (Subscription("main", 40001), Subscription("other", 40011));
        var custom = new ServiceRoute("c-0123456789ab", "Work", ServiceRoutes.NormalizeEntries("https://Intranet.Example.com/path\n*.openai.com\n10.9.0.0/16, 2001:db8::/32"), RouteTarget.Direct());
        var options = Options(new("streaming", "", "", RouteTarget.Automatic(other.Id)), new("ai", "", "", RouteTarget.Fixed(other.Id, other.Nodes[1].Id)), new("games", "", "", RouteTarget.Block()), custom);
        ConnectionInputPreflight.Validate([main, other], [], main, null, null, null, false, options);

        var folder = Path.Combine(Path.GetTempPath(), "weave-services-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = new MihomoConfigBuilder().Build([main, other], [], main.Id, null, options, folder);
            var yaml = File.ReadAllText(bundle.ConfigPath);
            string[] expected =
            [
                "DOMAIN-SUFFIX,intranet.example.com,DIRECT", "DOMAIN-SUFFIX,openai.com,DIRECT", "IP-CIDR,10.9.0.0/16,DIRECT,no-resolve", "IP-CIDR6,2001:db8::/32,DIRECT,no-resolve",
                $"RULE-SET,weave-ai,node-{other.Id}-{other.Nodes[1].Id}", $"RULE-SET,weave-streaming,sub-{other.Id}-auto", $"RULE-SET,weave-streaming-ip,sub-{other.Id}-auto,no-resolve", "RULE-SET,weave-games,REJECT",
            ];
            var positions = expected.Select(rule => yaml.IndexOf(rule, StringComparison.Ordinal)).ToArray();
            Assert.DoesNotContain(-1, positions);
            Assert.Equal(positions.Order(), positions);
            Assert.Contains("nameserver-policy:", yaml);
            Assert.Contains("'+.corp.example.com': 'https://dns.corp.example.com/dns-query'", yaml);
            Assert.Contains("'nas.home': ['192.168.1.10', 'fd00::1']", yaml);

            // The service rebuilds the same rules from what it receives.
            var received = BrokerProfile.FromLocal([main, other], [], main.Id, null, options);
            using var wire = new MemoryStream();
            await BrokerWire.WriteAsync(wire, received, default);
            wire.Position = 0;
            var built = (await BrokerWire.ReadAsync<BrokerProfile>(wire, default))!.Build(folder + "-service", "");
            var service = File.ReadAllText(built.ConfigPath);
            Assert.All(expected.Append("nameserver-policy:").Append("hosts:"), rule => Assert.Contains(rule, service));

            if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
            await using var process = new MihomoProcess(executable);
            var validation = await process.ValidateConfigAsync(bundle, default);
            Assert.True(validation.IsValid, validation.Diagnostics);
        }
        finally
        {
            await NativeSessionCleanup.DeleteAsync(folder);
            await NativeSessionCleanup.DeleteAsync(folder + "-service");
        }
    }

    [Fact]
    public void OtherModesIgnoreGroups()
    {
        var (main, other) = (Subscription("main", 40001), Subscription("other", 40011));
        var options = Options(new ServiceRoute("ai", "", "", RouteTarget.Automatic(other.Id)));
        Assert.Equal(2, MihomoConfigBuilder.RequiredSubscriptions([main, other], [], main.Id, options).Count);
        Assert.Equal(main.Id, Assert.Single(MihomoConfigBuilder.RequiredSubscriptions([main, other], [], main.Id, options with { RoutingMode = RoutingMode.Global })).Id);
        Assert.Null(BrokerProfile.FromLocal([main, other], [], main.Id, null, options with { RoutingMode = RoutingMode.Global }).Settings.Services);
    }

    [Fact]
    public void AMissingExitStopsTheConnectionInsteadOfChangingIt()
    {
        var main = Subscription("main", 40001);
        Assert.Throws<InvalidDataException>(() => ConnectionInputPreflight.Validate([main], [], main, null, null, null, false,
            Options(new ServiceRoute("ai", "", "", RouteTarget.Automatic("gone")))));
    }

    [Theory]
    [InlineData("exa!mple.com")]
    [InlineData("10.0.0.0/99")]
    [InlineData("a'b.example")]
    [InlineData("")]
    public void AnythingElseIsRefused(string text) => Assert.Throws<InvalidDataException>(() => ServiceRoutes.NormalizeEntries(text));

    [Fact]
    public void TheServiceDoesNotTrustGroups()
    {
        void Refused(params ServiceRoute[] routes) => Assert.Throws<InvalidDataException>(() => ServiceRoutes.Validate(routes));
        Refused(new ServiceRoute("ai", "", "example.com", RouteTarget.Direct()));
        Refused(new ServiceRoute("c-0123456789ab", "", "example.com,DIRECT\n- MATCH", RouteTarget.Direct()));
        Refused(new ServiceRoute("other", "", "example.com", RouteTarget.Direct()));
        Refused(new ServiceRoute("ai", "", "", RouteTarget.Direct()), new ServiceRoute("ai", "", "", RouteTarget.Block()));
    }

    [Theory]
    [InlineData("nas.home")]
    [InlineData("nas.home = router")]
    [InlineData("nas.home = 192.168.1.010")]
    [InlineData("nas home = 1.1.1.1")]
    [InlineData("nas.home = 1.1.1.1\nnas.home = 1.1.1.2")]
    [InlineData("nas.home = fe80::1%3")]
    [InlineData("nas.home = http://dns.example/")]
    public void WrongNamesAreExplained(string text) => Assert.Throws<InvalidDataException>(() => NameRules.Parse(text));

    [Theory]
    [InlineData(AutomaticStrategy.LowestLatency, "url-test")]
    [InlineData(AutomaticStrategy.Failover, "fallback")]
    [InlineData(AutomaticStrategy.LoadBalance, "load-balance")]
    public async Task TheCoreAcceptsEveryWayToPickANode(AutomaticStrategy strategy, string type)
    {
        var main = Subscription("main", 40001);
        var options = Options() with { AutomaticStrategy = strategy };
        var folder = Path.Combine(Path.GetTempPath(), "weave-strategy-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = new MihomoConfigBuilder().Build([main], [], main.Id, null, options, folder);
            Assert.Contains("type: " + type, File.ReadAllText(bundle.ConfigPath));
            var service = BrokerProfile.FromLocal([main], [], main.Id, null, options).Build(folder + "-service", "");
            Assert.Contains("type: " + type, File.ReadAllText(service.ConfigPath));
            if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
            await using var process = new MihomoProcess(executable);
            var validation = await process.ValidateConfigAsync(bundle, default);
            Assert.True(validation.IsValid, validation.Diagnostics);
        }
        finally
        {
            await NativeSessionCleanup.DeleteAsync(folder);
            await NativeSessionCleanup.DeleteAsync(folder + "-service");
        }
    }

    [Fact]
    public async Task AnExitCanKeepToSomeOfTheNodes()
    {
        using var importer = new SubscriptionImporter();
        var main = importer.ImportText("main", "inline://main", "proxies: [{name: 'weave 日本', type: socks5, server: 127.0.0.1, port: 40001}, {name: '香港 (HK) 01', type: socks5, server: 127.0.0.1, port: 40002}, {name: HK-2, type: socks5, server: 127.0.0.1, port: 40003}]");
        var words = SubscriptionOptions.NormalizeWords("hk，(HK)")!;
        var options = Options(new("ai", "", "", RouteTarget.Automatic(main.Id, words)), new("games", "", "", RouteTarget.Automatic(main.Id, words)));
        ConnectionInputPreflight.Validate([main], [], main, null, null, null, false, options);
        var none = Assert.Throws<InvalidDataException>(() => ConnectionInputPreflight.Validate([main], [], main, null, null, null, false, Options(new ServiceRoute("ai", "", "", RouteTarget.Automatic(main.Id, "weave-")))));
        Assert.Contains("AI", none.Message);

        var folder = Path.Combine(Path.GetTempPath(), "weave-words-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = new MihomoConfigBuilder().Build([main], [], main.Id, null, options, folder);
            var group = MihomoConfigBuilder.AutomaticGroup(main.Id, words);
            var yaml = File.ReadAllText(bundle.ConfigPath);
            Assert.Equal(2, yaml.Split("name: '" + group + "'").Length);
            Assert.Contains("RULE-SET,weave-ai," + group, yaml);
            var service = BrokerProfile.FromLocal([main], [], main.Id, null, options).Build(folder + "-service", "");
            Assert.Contains("RULE-SET,weave-games," + group, File.ReadAllText(service.ConfigPath));

            if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
            await using var process = new MihomoProcess(executable);
            await process.StartAsync(bundle, default);
            using var client = new HttpClient { DefaultRequestHeaders = { Authorization = new("Bearer", bundle.ControllerSecret) } };
            using var answer = System.Text.Json.JsonDocument.Parse(await client.GetStringAsync($"http://127.0.0.1:{bundle.ControllerPort}/proxies/{group}"));
            Assert.Equal(["香港 (HK) 01", "HK-2"], answer.RootElement.GetProperty("all").EnumerateArray().Select(name => name.GetString()!.Split("::")[1]));
        }
        finally
        {
            await NativeSessionCleanup.DeleteAsync(folder);
            await NativeSessionCleanup.DeleteAsync(folder + "-service");
        }
    }

    [Fact]
    public async Task AnExitCanUseEverySubscription()
    {
        using var importer = new SubscriptionImporter();
        SubscriptionRecord Of(string name, int port) => importer.ImportText(name, "inline://" + name, $"proxies: [{{name: 'HK {name}', type: socks5, server: 127.0.0.1, port: {port}}}, {{name: 'JP {name}', type: socks5, server: 127.0.0.1, port: {port + 1}}}]");
        var (main, other) = (Of("main", 40001), Of("other", 40011));
        var third = Subscription("third", 40021);
        SubscriptionRecord[] library = [main, other, third];
        var words = Options(new ServiceRoute("ai", "", "", RouteTarget.Automatic(RouteTarget.AllSubscriptions, "HK")));
        ConnectionInputPreflight.Validate(library, [], main, null, null, null, false, words);
        // A subscription without such a node is not loaded.
        Assert.Equal([main.Id, other.Id], MihomoConfigBuilder.RequiredSubscriptions(library, [], main.Id, words).Select(item => item.Id));
        Assert.Throws<InvalidDataException>(() => ConnectionInputPreflight.Validate(library, [], main, null, null, null, false,
            Options(new ServiceRoute("ai", "", "", RouteTarget.Automatic(RouteTarget.AllSubscriptions, "Mars")))));
        Assert.Contains("HK / ", new RouteTargetLabelCatalog(library).Resolve(words.Services[0].Target).Label("zh-CN"));

        // Once the core refuses the only matching nodes, the group is blocked instead of going elsewhere.
        var odd = importer.ImportText("odd", "inline://odd", "proxies: [{name: 'SG 1', type: socks5, server: 127.0.0.1, port: 40031}]");
        odd = new() { Id = odd.Id, Name = odd.Name, Source = odd.Source, Payload = "", ProviderYaml = odd.ProviderYaml.Replace("socks5", "unknown"), Nodes = odd.Nodes };
        var screened = await new CoreNodeScreen().ApplyAsync(null, () => throw new InvalidOperationException(), [main, odd], [], main.Id, null,
            Options(new ServiceRoute("ai", "", "", RouteTarget.Automatic(RouteTarget.AllSubscriptions, "SG"))), default);
        Assert.Equal(RouteKind.Block, screened.Options.Services[0].Target.Kind);

        var options = words with { Services = [.. words.Services, new("games", "", "", RouteTarget.Automatic(RouteTarget.AllSubscriptions))] };
        var folder = Path.Combine(Path.GetTempPath(), "weave-all-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = new MihomoConfigBuilder().Build(library, [], main.Id, null, options, folder);
            var service = BrokerProfile.FromLocal(library, [], main.Id, null, options).Build(folder + "-service", "");
            Assert.Contains("RULE-SET,weave-games,sub-all-subscriptions-auto", File.ReadAllText(service.ConfigPath));

            if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
            await using var process = new MihomoProcess(executable);
            await process.StartAsync(bundle, default);
            using var client = new HttpClient { DefaultRequestHeaders = { Authorization = new("Bearer", bundle.ControllerSecret) } };
            async Task<string[]> Members(string? limit)
            {
                using var answer = System.Text.Json.JsonDocument.Parse(await client.GetStringAsync($"http://127.0.0.1:{bundle.ControllerPort}/proxies/{MihomoConfigBuilder.AutomaticGroup(RouteTarget.AllSubscriptions, limit)}"));
                return answer.RootElement.GetProperty("all").EnumerateArray().Select(name => name.GetString()!.Split("::")[1]).ToArray();
            }
            Assert.Equal(["HK main", "HK other"], await Members("HK"));
            Assert.Equal(6, (await Members(null)).Length);
        }
        finally
        {
            await NativeSessionCleanup.DeleteAsync(folder);
            await NativeSessionCleanup.DeleteAsync(folder + "-service");
        }
    }

    [Fact]
    public void AListKeepsWhatWeaveCanUse()
    {
        var text = "\uFEFF# ads\r\n+.Ads.example\r\n.cdn.example\r\nexact.example\r\n10.0.0.0/8\r\nDOMAIN-SUFFIX,video.example,no-resolve\r\nDOMAIN,one.example\r\nDOMAIN-KEYWORD,Track\r\nIP-CIDR6,2001:db8::/32,no-resolve\r\nPROCESS-NAME,a.exe\r\nexact.example\r\n";
        var list = RuleList.Parse(text);
        Assert.Equal("+.ads.example\n.cdn.example\nexact.example\n10.0.0.0/8\n+.video.example\none.example\nDOMAIN-KEYWORD,track\n2001:db8::/32", list.Entries);
        Assert.Equal((8, 1), (list.Count, list.Skipped));
        Assert.True(RuleList.IsValid(list.Entries));
        Assert.Equal("+.a.example\nb.example", RuleList.Parse("payload:\n  # ads\n  - '+.a.example'\n  - \"b.example\" # two\n").Entries);
        Assert.Equal("+.a.example\nb.example", RuleList.Parse("payload: ['+.a.example', b.example]").Entries);
    }

    [Theory]
    [InlineData("")]
    [InlineData("<!DOCTYPE html>\n<html><head><title>404 not found</title></head>\nerror\n</html>")]
    [InlineData("proxies: []\nrules: []")]
    public void AnotherPageIsNotAList(string text) => Assert.Throws<InvalidDataException>(() => RuleList.Parse(text));

    [Fact]
    public async Task AListIsDownloadedAndReachesTheCoreThroughTheService()
    {
        using var client = new HttpClient(new Page("payload:\n" + string.Concat(Enumerable.Range(0, 100_000).Select(index => $"  - '+.host{index}.ads.example'\n")) + "  - '192.0.2.0/24'\n  - 'DOMAIN-KEYWORD,tracker'\n"));
        using var importer = new SubscriptionImporter(client);
        await Assert.ThrowsAsync<InvalidDataException>(() => importer.DownloadListAsync("http://lists.example/ads.yaml", default));
        var (address, list) = await importer.DownloadListAsync(" https://lists.example/ads.yaml ", default);
        Assert.Equal(100_002, list.Count);

        var main = Subscription("main", 40001);
        var options = Options(new ServiceRoute("c-0123456789ab", "Ads", list.Entries, RouteTarget.Block(), address, DateTimeOffset.UtcNow));
        ConnectionInputPreflight.Validate([main], [], main, null, null, null, false, options);
        using var wire = new MemoryStream();
        await BrokerWire.WriteAsync(wire, BrokerProfile.FromLocal([main], [], main.Id, null, options), default);
        Assert.DoesNotContain("lists.example", System.Text.Encoding.UTF8.GetString(wire.ToArray()));
        wire.Position = 0;
        var folder = Path.Combine(Path.GetTempPath(), "weave-list-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = (await BrokerWire.ReadAsync<BrokerProfile>(wire, default))!.Build(folder + "-service", "");
            var yaml = File.ReadAllText(bundle.ConfigPath);
            Assert.All(["RULE-SET,weave-c-0123456789ab,REJECT", "RULE-SET,weave-c-0123456789ab-key,REJECT", "RULE-SET,weave-c-0123456789ab-ip,REJECT,no-resolve"], rule => Assert.Contains(rule, yaml));

            if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
            await using var process = new MihomoProcess(executable);
            await process.StartAsync(new MihomoConfigBuilder().Build([main], [], main.Id, null, options, folder), default);
        }
        finally
        {
            await NativeSessionCleanup.DeleteAsync(folder);
            await NativeSessionCleanup.DeleteAsync(folder + "-service");
        }
    }

    [Fact]
    public void TheServiceDoesNotTrustLists()
    {
        void Refused(ServiceRoute route) => Assert.Throws<InvalidDataException>(() => ServiceRoutes.Validate([route]));
        Refused(new("c-0123456789ab", "", "a.example'\n  - MATCH", RouteTarget.Direct(), ""));
        Refused(new("c-0123456789ab", "", "", RouteTarget.Direct(), ""));
        Refused(new("c-0123456789ab", "", "DOMAIN-KEYWORD,a,DIRECT", RouteTarget.Direct(), ""));
        Refused(new("ai", "", "", RouteTarget.Direct(), ""));
    }

    private sealed class Page(string text) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) =>
            Task.FromResult(new HttpResponseMessage { Content = new StringContent(text) });
    }
}
