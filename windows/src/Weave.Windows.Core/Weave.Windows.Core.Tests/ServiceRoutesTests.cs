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
            var group = MihomoConfigBuilder.AutomaticGroup(main, words);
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
}
