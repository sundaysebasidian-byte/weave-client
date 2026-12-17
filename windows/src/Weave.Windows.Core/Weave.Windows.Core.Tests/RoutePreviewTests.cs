namespace Weave.Windows.Core.Tests;

public sealed class RoutePreviewTests
{
    private static readonly SubscriptionRecord Profile = new()
    {
        Id = "safe-fixture", Name = "Fixture label", Source = "", Payload = "", ProviderYaml = "",
        Nodes = [new ProxyNode { Id = "n1", Name = "Fixture node", Protocol = "vmess" }],
    };

    private static RoutePreviewDraft Draft(string app = "", string host = "example.test", string ip = "203.0.113.9",
        string dst = "443", string src = "", string? protocol = "tcp") => new(app, host, ip, dst, src, protocol);
    private static RoutePreviewSettings Settings(RoutingMode mode = RoutingMode.Rule, bool block = false, bool geo = false,
        string local = "", string? node = null) => new(mode, block, geo, local, Profile.Id, node, false, false, null, null);
    private static WindowsAppRoute Rule(string name, RouteTarget target) => new() { ProcessName = name, DisplayName = "", Target = target };
    private static RoutePreviewResult Explain(RoutePreviewDraft input, RoutePreviewSettings options, params WindowsAppRoute[] routes) =>
        RoutePreview.Explain(input, options, routes, [Profile]);

    [Fact]
    public void MissingPathCannotSkipAnEarlierRule()
    {
        var cfg = Settings(local: "DOMAIN,example.test,REJECT\nPROCESS-PATH,C:/Fixture/Test/browser.exe,REJECT");
        var rules = Rule("browser.exe", RouteTarget.Direct());
        var unknown = Explain(Draft(app:"BROWSER.exe"), cfg, rules);
        Assert.Equal(RoutePreviewState.Unknown, unknown.State);
        Assert.Equal("应用路径规则", unknown.StageKey);
        Assert.Null(unknown.TargetKey);
        var exact = Explain(Draft(app:@"c:\fixture\test\BROWSER.exe"), cfg, rules);
        Assert.Equal("应用路径规则", exact.StageKey);
        Assert.Equal("阻止", exact.TargetKey);
        var different = Explain(Draft(app:@"C:\other\browser.exe"), cfg, rules);
        Assert.Equal("应用名称规则", different.StageKey);
        Assert.Equal("直连", different.TargetKey);
    }

    [Fact]
    public void GlobalAndDirectIgnoreInactiveRulesButNotPortBlocks()
    {
        var broken = Rule("bad,rule.exe", RouteTarget.Fixed("missing", "n1"));
        foreach (var mode in new[] { RoutingMode.Global, RoutingMode.Direct })
        {
            var cfg = Settings(mode, block:true, local:"unparseable");
            Assert.Equal(RoutePreviewState.Unknown, Explain(Draft(dst:""), cfg, broken).State);
            Assert.Null(Explain(Draft(dst:""), cfg, broken).TargetKey);
            Assert.Equal("阻止", Explain(Draft(dst:"3478", protocol:"tcp"), cfg, broken).TargetKey);
            Assert.Equal("阻止", Explain(Draft(dst:"19309"), cfg, broken).TargetKey);
            var known = Explain(Draft(dst:"3477"), cfg, broken);
            Assert.Equal(RoutePreviewState.Match, known.State);
            Assert.Equal(mode==RoutingMode.Direct ? "直连" : "默认出口：自动测速", known.TargetKey);
        }
        Assert.Equal(RoutePreviewState.InvalidSettings, Explain(Draft(), Settings(), broken).State);
    }

    [Fact]
    public void UnknownMetadataNeverBecomesAClaimAboutTheDefaultExit()
    {
        var src = Explain(Draft(), Settings(local:"SRC-PORT,1024-65535,REJECT\nDOMAIN,example.test,DIRECT"));
        Assert.Equal(RoutePreviewState.Unknown, src.State);
        Assert.Null(src.TargetKey);
        Assert.Equal("阻止", Explain(Draft(src:"1024"), Settings(local:"SRC-PORT,1024-65535,REJECT")).TargetKey);
        Assert.Equal(RoutePreviewState.Unknown, Explain(Draft(ip:""), Settings()).State);
        var geo = Explain(Draft(), Settings(geo:true));
        Assert.Equal(RoutePreviewState.Unknown, geo.State);
        Assert.Equal("国内直连", geo.StageKey);
        Assert.Null(geo.TargetKey);
        Assert.Equal("直连", Explain(Draft(ip:"192.168.1.5"), Settings(geo:true)).TargetKey);
        Assert.Equal("直连", Explain(Draft(ip:"fc01::3"), Settings(geo:true)).TargetKey);
        Assert.Equal("默认出口：固定节点", Explain(Draft(), Settings(node:"n1")).TargetKey);
    }

    [Fact]
    public void InputAndActiveTargetsAreValidatedWithoutExposingTheValue()
    {
        foreach (var invalid in new[] {
            Draft(app:"a,evil.exe"), Draft(app:@"C:\*.exe"), Draft(app:"x.exe\r\ny.exe"),
            Draft(host:"https://do-not-echo@example.test/token"), Draft(host:"192.168.01.5", ip:""),
            Draft(host:"::1", ip:"::2"), Draft(dst:"65536"), Draft(src:"0"),
        })
        {
            var result = Explain(invalid, Settings());
            Assert.Equal(RoutePreviewState.InvalidInput, result.State);
            Assert.Null(result.TargetKey);
            Assert.DoesNotContain("do-not-echo", result.DetailKey);
        }
        var stale = Explain(Draft(app:"a.exe"), Settings(), Rule("a.exe", RouteTarget.Fixed(Profile.Id, "missing")));
        Assert.Equal(RoutePreviewState.InvalidSettings, stale.State);
        Assert.Equal(RoutePreviewState.InvalidSettings, Explain(Draft(), Settings(local:"IP-CIDR6,fe80::%1/64,DIRECT")).State);
        Assert.Equal(RoutePreviewState.InvalidSettings, Explain(Draft(), Settings(node:"missing")).State);
        var brokenChain = Settings(node:"n1") with { Chain = true, EntrySubscriptionId = Profile.Id, EntryNodeId = "n1" };
        Assert.Equal(RoutePreviewState.InvalidSettings, Explain(Draft(), brokenChain).State);
        Assert.Equal("直连", Explain(Draft(), brokenChain with { Mode = RoutingMode.Direct }).TargetKey);
    }

    [Fact]
    public void RuleBoundaryChecksDoNotResolveOrPromoteALaterMatch()
    {
        Assert.Equal("默认出口：自动测速", Explain(Draft(host:"notexample.test"), Settings(local:"DOMAIN-SUFFIX,example.test,REJECT")).TargetKey);
        Assert.Equal("阻止", Explain(Draft(host:"sub.example.test"), Settings(local:"DOMAIN-SUFFIX,EXAMPLE.TEST,REJECT")).TargetKey);
        Assert.Equal(RoutePreviewState.Unknown, Explain(Draft(host:"EXAMPLE.TEST"), Settings(local:"DOMAIN,example.test,REJECT")).State);
        Assert.Equal(RoutePreviewState.Unknown, Explain(Draft(host:"SUB.EXAMPLE.TEST"), Settings(local:"DOMAIN-SUFFIX,example.test,REJECT")).State);
        Assert.Equal("默认出口：自动测速", Explain(Draft(host:"OTHER.TEST"), Settings(local:"DOMAIN,example.test,REJECT")).TargetKey);
        Assert.Equal("阻止", Explain(Draft(ip:"203.0.113.11"), Settings(local:"IP-CIDR,203.0.113.14/24,REJECT")).TargetKey);
        Assert.Equal("阻止", Explain(Draft(ip:"::ffff:203.0.113.11"), Settings(local:"IP-CIDR,203.0.113.0/24,REJECT")).TargetKey);
        Assert.Null(Explain(Draft(ip:""), Settings(local:"IP-CIDR,203.0.113.0/24,REJECT\nDOMAIN,example.test,DIRECT")).TargetKey);
        Assert.Equal("直连", Explain(Draft(ip:"198.51.100.9"), Settings(local:"IP-CIDR,203.0.113.0/24,REJECT\nDOMAIN,example.test,DIRECT")).TargetKey);
        Assert.Equal("默认出口：自动测速", Explain(Draft(host:"different.test"), Settings(local:"DOMAIN,example.test,REJECT")).TargetKey);
        Assert.Equal(RoutePreviewState.Unknown, Explain(Draft(host:""), Settings(local:"DOMAIN,example.test,REJECT")).State);
        Assert.Null(Explain(Draft(protocol:null), Settings(local:"NETWORK,udp,REJECT\nDOMAIN,example.test,DIRECT")).TargetKey);
        Assert.Equal("直连", Explain(Draft(protocol:"tcp"), Settings(local:"NETWORK,udp,REJECT\nDOMAIN,example.test,DIRECT")).TargetKey);
        Assert.Equal("直连", Explain(Draft(app:@"c:\工具\x.exe"), Settings(local:"PROCESS-PATH,C:/工具/X.exe,DIRECT")).TargetKey);
    }

    [Fact]
    public void ForwardingCandidatesStayUnresolvedUntilProtocolEligibilityIsKnown()
    {
        var http = new SubscriptionRecord { Id = "http-fixture", Name = "", Source = "", Payload = "", ProviderYaml = "",
            Nodes = [new ProxyNode { Id = "http-only", Name = "", Protocol = "http" }] };
        var fixedHttp = Settings(local:"NETWORK,udp,PROXY\nDOMAIN,example.test,REJECT") with
            { DefaultSubscriptionId = http.Id, DefaultNodeId = "http-only" };
        RoutePreviewResult Look(RoutePreviewDraft input, RoutePreviewSettings options, params WindowsAppRoute[] routes) =>
            RoutePreview.Explain(input, options, routes, [http, Profile]);
        static void Candidate(RoutePreviewResult result, string key)
        {
            Assert.Equal(RoutePreviewState.Unknown, result.State);
            Assert.Null(result.TargetKey);
            Assert.Equal(key, result.ConfiguredCandidateKey);
            Assert.Equal(true, result.EligibilityKey is { Length: > 0 });
        }
        var udp = Draft(protocol:"udp");
        var tcp = Draft(protocol:"tcp");
        var unspecified = Draft(protocol:null);
        var candidate = Look(udp, fixedHttp);
        Candidate(candidate, "默认出口：固定节点");
        Assert.Equal("自定义规则", candidate.StageKey);
        Assert.Equal("匹配了网络协议规则。", candidate.DetailKey);
        Assert.Equal("阻止", Look(tcp, fixedHttp).TargetKey);
        var unseenProtocol = Look(unspecified, fixedHttp);
        Assert.Equal(RoutePreviewState.Unknown, unseenProtocol.State);
        Assert.Null(unseenProtocol.TargetKey);
        Assert.Null(unseenProtocol.ConfiguredCandidateKey);
        Assert.Null(unseenProtocol.EligibilityKey); // An earlier predicate is unknown, not an eligible candidate.

        var terminal = fixedHttp with { LocalRules = "" };
        var appFix = Rule("browser.exe", RouteTarget.Fixed(http.Id, "http-only"));
        var appAuto = Rule("browser.exe", RouteTarget.Automatic(http.Id));
        Candidate(Look(udp with { Application = "browser.exe" }, terminal, appFix), "应用指定：固定节点");
        Candidate(Look(unspecified with { Application = "browser.exe" }, terminal, appAuto), "应用指定：自动测速");
        Assert.Equal("应用指定：固定节点", Look(tcp with { Application = "browser.exe" }, terminal, appFix).TargetKey);
        Candidate(Look(udp, terminal), "默认出口：固定节点");
        Candidate(Look(unspecified, terminal), "默认出口：固定节点");
        Candidate(Look(udp, terminal with { DefaultNodeId = null }), "默认出口：自动测速");
        Candidate(Look(unspecified, terminal with { Mode = RoutingMode.Global, LocalRules = "not parsed" }), "默认出口：固定节点");
        Assert.Equal("默认出口：固定节点", Look(tcp, terminal).TargetKey);
        var chain = terminal with { Chain = true, EntryNodeId = "http-only", EntrySubscriptionId = http.Id,
            DefaultSubscriptionId = Profile.Id, DefaultNodeId = "n1" };
        Candidate(Look(udp, chain), "默认出口：链式代理");
        Candidate(Look(unspecified, chain), "默认出口：链式代理");
        Assert.Equal("默认出口：链式代理", Look(tcp, chain).TargetKey);

        foreach (var protocol in new string?[] { null, "udp" })
        {
            var input = Draft(protocol: protocol);
            foreach (var target in new[] { "DIRECT", "REJECT" })
            {
                var match = Look(input, terminal with { LocalRules = $"DOMAIN,example.test,{target}" });
                Assert.Equal(RoutePreviewState.Match, match.State);
                Assert.Equal(target == "DIRECT" ? "直连" : "阻止", match.TargetKey);
                Assert.Null(match.ConfiguredCandidateKey);
                Assert.Null(match.EligibilityKey);
            }
            var direct = Look(input, terminal with { Mode = RoutingMode.Direct });
            Assert.Equal("直连", direct.TargetKey);
            Assert.Null(direct.ConfiguredCandidateKey);
            var privateRange = Look(input with { Address = "192.168.2.8" }, terminal);
            Assert.Equal("直连", privateRange.TargetKey);
            Assert.Null(privateRange.ConfiguredCandidateKey);
        }
        var portBlock = Look(udp with { DestinationPort = "3478" }, terminal with { PortBlock = true });
        Assert.Equal("阻止", portBlock.TargetKey);
        Assert.Null(portBlock.ConfiguredCandidateKey);
        var missingPort = Look(udp with { DestinationPort = "" }, terminal with { PortBlock = true });
        Assert.Equal(RoutePreviewState.Unknown, missingPort.State);
        Assert.Null(missingPort.ConfiguredCandidateKey);
        var missingPath = Look(udp with { Application = "browser.exe" },
            terminal with { LocalRules = "PROCESS-PATH,C:/Fixture/browser.exe,REJECT" }, appFix);
        Assert.Equal(RoutePreviewState.Unknown, missingPath.State);
        Assert.Null(missingPath.ConfiguredCandidateKey);

        var prior = L.Language;
        try
        {
            L.Language = "en";
            Assert.Equal("Configured candidate: Default exit: fixed node", L.F($"配置候选：{L.T(candidate.ConfiguredCandidateKey!)}"));
            Assert.Equal(true, L.T(candidate.EligibilityKey!).Contains("may skip", StringComparison.Ordinal));
            L.Language = "zh-CN";
            Assert.Equal("配置候选：默认出口：固定节点", L.F($"配置候选：{L.T(candidate.ConfiguredCandidateKey!)}"));
            Assert.Equal(true, L.T(candidate.EligibilityKey!).Contains("可能跳过", StringComparison.Ordinal));
        }
        finally { L.Language = prior; }
    }
}
