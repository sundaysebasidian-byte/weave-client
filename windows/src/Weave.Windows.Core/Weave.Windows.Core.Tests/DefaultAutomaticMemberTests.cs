using System.Net;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class DefaultAutomaticMemberTests
{
    private static SubscriptionRecord Profile(string id = "alpha", string label = "Applied") => new()
    {
        Id = id, Name = label, Source = "inline://synthetic", ProviderYaml = "", Payload = "",
        Nodes =
        [
            new() { Id = "id-a", Name = "Fast historical A", RawName = "A / one", Protocol = "http" },
            new() { Id = "id-b", Name = "Selected B", RawName = "B / two", Protocol = "ss" }
        ],
    };
    private static RuntimeBundle Bundle(SubscriptionRecord profile, bool automatic = true) => new()
    {
        Directory = "", ConfigPath = "", MixedPort = 31001, ControllerPort = 31002, ControllerSecret = "test-only-local-token",
        DefaultAutomaticExit = automatic ? DefaultAutomaticExit.Capture(profile, [profile, Profile("other")]) : null,
    };
    private static string Selector(string now = "sub-alpha-auto", string? all = null, string type = "Selector",
        string name = "DEFAULT") =>
        $$"""{"name":{{JsonSerializer.Serialize(name)}},"type":{{JsonSerializer.Serialize(type)}},"now":{{JsonSerializer.Serialize(now)}},"all":{{all ?? """["sub-alpha-auto","sub-other-auto"]"""}},"history":[],"alive":false}""";
    private static string Members(string now = "weave-alpha::B / two", string? all = null, string type = "URLTest",
        string name = "sub-alpha-auto", string fixedName = "") =>
        $$"""{"name":{{JsonSerializer.Serialize(name)}},"type":{{JsonSerializer.Serialize(type)}},"now":{{JsonSerializer.Serialize(now)}},"all":{{all ?? """["weave-alpha::A / one","weave-alpha::B / two"]"""}},"fixed":{{JsonSerializer.Serialize(fixedName)}},"history":[],"alive":false,"testUrl":"https://fixture.invalid/never-called"}""";

    [Fact]
    public async Task ReadsActualSelectedMemberNotHistoricalFastestWithExactlyTwoAuthenticatedLocalGets()
    {
        var profile = Profile();
        var handler = new Handler(Selector(), Members());
        using var controller = new MihomoController(Bundle(profile), handler);
        Assert.Equal("id-b", await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Equal(new[] { "/proxies/DEFAULT", "/proxies/sub-alpha-auto" }, handler.Paths);
        // Actual existing history is explicitly contradictory to the core
        // selection; the applied dashboard remains Auto, not a fake last test.
        var history = new SubscriptionNodeHistory();
        history.For(profile).Record("id-a", 1);
        history.For(profile).Record("id-b", 200);
        var applied = Applied(profile);
        Assert.Null(applied.LastTest(history));
        Assert.Equal(1, new DashboardExitView(applied.Selection,DashboardExitSource.Draft).LastTest(history));
        Assert.Equal("Selected B", AutomaticMemberSample.Resolve(applied, "id-b", DateTimeOffset.UnixEpoch)?.Name);
    }

    [Fact]
    public async Task ExactRosterPermitsOrderChangeAndRealMemberSwitchAcrossExplicitReads()
    {
        var profile = Profile();
        var handler = new Handler(Selector(), Members(), Selector(),
            Members("weave-alpha::A / one", """["weave-alpha::B / two","weave-alpha::A / one"]"""));
        using var controller = new MihomoController(Bundle(profile), handler);
        Assert.Equal("id-b", await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Equal("id-a", await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Equal(4, handler.Paths.Count);
    }

    [Theory]
    [InlineData("wrong-selection")]
    [InlineData("foreign-default")]
    [InlineData("missing-default")]
    [InlineData("duplicate-default")]
    [InlineData("wrong-name")]
    [InlineData("wrong-type")]
    [InlineData("duplicate-property")]
    [InlineData("malformed")]
    public async Task DefaultMustMatchAppliedSelectorAndWholeExpectedRoster(string defect)
    {
        var body = defect switch
        {
            "wrong-selection" => Selector("sub-other-auto"),
            "foreign-default" => Selector(all: """["sub-alpha-auto","evil"]"""),
            "missing-default" => Selector(all: """["sub-alpha-auto"]"""),
            "duplicate-default" => Selector(all: """["sub-alpha-auto","sub-alpha-auto"]"""),
            "wrong-name" => Selector(name:"OTHER"),
            "wrong-type" => Selector(type:"URLTest"),
            "duplicate-property" => Selector().Replace("\"name\":\"DEFAULT\"", "\"now\":\"evil\",\"name\":\"DEFAULT\""),
            _ => "{"
        };
        var handler = new Handler(body);
        using var controller = new MihomoController(Bundle(Profile()), handler);
        Assert.Null(await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Single(handler.Paths);
    }

    [Theory]
    [InlineData("foreign-now")]
    [InlineData("fallback")]
    [InlineData("foreign-roster")]
    [InlineData("same-prefix-wrong-roster")]
    [InlineData("missing-roster")]
    [InlineData("duplicate-roster")]
    [InlineData("wrong-name")]
    [InlineData("wrong-type")]
    [InlineData("forced-member")]
    [InlineData("missing-fixed")]
    [InlineData("bad-fixed")]
    [InlineData("duplicate-now")]
    [InlineData("non-string-member")]
    [InlineData("oversized")]
    [InlineData("malformed")]
    public async Task MemberMustMatchEntireAppliedProviderNotMerelyPrefixOrAnyKnownName(string defect)
    {
        var body = defect switch
        {
            "foreign-now" => Members("weave-other::B / two"),
            "fallback" => Members("COMPATIBLE"),
            "foreign-roster" => Members(all:"""["weave-alpha::B / two","weave-other::A / one"]"""),
            "same-prefix-wrong-roster" => Members(all:"""["weave-alpha::B / two","weave-alpha::A / changed"]"""),
            "missing-roster" => Members(all:"""["weave-alpha::B / two"]"""),
            "duplicate-roster" => Members(all:"""["weave-alpha::B / two","weave-alpha::B / two"]"""),
            "wrong-name" => Members(name:"sub-other-auto"),
            "wrong-type" => Members(type:"Selector"),
            "forced-member" => Members(fixedName:"weave-alpha::B / two"),
            "missing-fixed" => Members().Replace("\"fixed\":\"\",",""),
            "bad-fixed" => Members().Replace("\"fixed\":\"\"","\"fixed\":null"),
            "duplicate-now" => Members().Replace("\"fixed\":\"\"","\"now\":\"COMPATIBLE\",\"fixed\":\"\""),
            "non-string-member" => Members(all:"""[null,"weave-alpha::B / two"]"""),
            "oversized" => Members().Replace("\"history\":[]","\"history\":\"" + new string('a', 4*1024*1024) + "\""),
            _ => "[]"
        };
        var handler = new Handler(Selector(), body);
        using var controller = new MihomoController(Bundle(Profile()), handler);
        Assert.Null(await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Equal(2, handler.Paths.Count);
    }

    [Fact]
    public async Task DirectFixedChainOrUnboundRuntimeDoesNotQuery()
    {
        var handler = new Handler();
        using var controller = new MihomoController(Bundle(Profile(), false), handler);
        Assert.Null(await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Empty(handler.Paths);
    }

    [Theory]
    [InlineData(HttpStatusCode.Redirect)]
    [InlineData(HttpStatusCode.Unauthorized)]
    [InlineData(HttpStatusCode.NotFound)]
    [InlineData(HttpStatusCode.ServiceUnavailable)]
    public async Task NonSuccessNeverFollowsOrRetries(HttpStatusCode code)
    {
        var handler = new Handler(Selector()) { Status = code };
        using var controller = new MihomoController(Bundle(Profile()), handler);
        Assert.Null(await controller.ReadDefaultAutomaticMemberAsync(CancellationToken.None));
        Assert.Single(handler.Paths);
    }

    [Fact]
    public async Task CallerCancellationPropagatesAndDoesNotReadNextGroup()
    {
        using var user = new CancellationTokenSource();
        var handler = new Handler(Selector()) { During = () => user.Cancel() };
        using var controller = new MihomoController(Bundle(Profile()), handler);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => controller.ReadDefaultAutomaticMemberAsync(user.Token));
        Assert.Single(handler.Paths);
    }

    [Fact]
    public async Task SameEndpointRevisionChangeAndReplacedEndpointRejectLateResult()
    {
        var original = new ConnectionEndpoint(1, false, new Dictionary<string, int>());
        var latest = original; long revision = 30;
        foreach (bool replace in new[] { false, true })
        {
            latest = original; revision = 30;
            var identity = new DiagnosticEvidenceIdentity(original, revision);
            var held = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
            var reading = AutomaticMemberSample.ReadAsync(Applied(Profile()),
                () => !DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, identity, () => revision, () => latest, () => true),
                _ => held.Task, CancellationToken.None);
            if (replace) latest = original with { };
            else revision++;
            held.SetResult("id-b");
            Assert.Null(await reading);
        }
    }

    [Fact]
    public async Task StartStaleOrDraftOrUnknownCannotCallRead()
    {
        var p = Profile();
        var draft = new DashboardExitView(DashboardExitSelection.Draft(false, false, false, p, null, false), DashboardExitSource.Draft);
        var fixedView = new DashboardExitView(DashboardExitSelection.Capture(RoutingMode.Rule, false, [p], p.Id, "id-a"), DashboardExitSource.Applied);
        foreach (var view in new DashboardExitView?[] { draft, fixedView, null })
            Assert.Null(await AutomaticMemberSample.ReadAsync(view, () => true, _ => throw new Exception("must not read"), CancellationToken.None));
        Assert.Null(await AutomaticMemberSample.ReadAsync(Applied(p), () => false, _ => throw new Exception("must not read"), CancellationToken.None));
    }

    [Fact]
    public async Task OriginalAppliedRecordNotEditableReplacementNamesAndMissingIdStayUnknown()
    {
        var original = Profile();
        var applied = Applied(original);
        original.Name = "Renamed after connect";
        var replacement = Profile("alpha", "Edited");
        Assert.NotSame(original, replacement);
        var sample = await AutomaticMemberSample.ReadAsync(applied, () => true, _ => Task.FromResult<string?>("id-b"), CancellationToken.None);
        Assert.Equal("Applied", sample?.Profile);
        Assert.Equal("Selected B", sample?.Name);
        Assert.Null(AutomaticMemberSample.Resolve(applied, "id-unknown", DateTimeOffset.UnixEpoch));
    }

    [Fact]
    public void AppliedDuplicateDisplayLabelIdentifiesActualRawNameAndNotFirstRow()
    {
        var p = Profile();
        p.Nodes[1] = new ProxyNode { Id = "id-b", Name = p.Nodes[0].Name, RawName = "B actual", Protocol = "ss" };
        var sample = AutomaticMemberSample.Resolve(Applied(p),"id-b",DateTimeOffset.UnixEpoch);
        Assert.Equal("B actual", sample?.Name);
    }

    [Fact]
    public void AmbiguousRuntimeIdentityFailsClosedWithoutThrowing()
    {
        var p = Profile();
        p.Nodes[1] = new ProxyNode { Id = p.Nodes[0].Id, Name = "B", RawName = "B", Protocol = "ss" };
        Assert.Null(DefaultAutomaticExit.Capture(p,[p]));
        Assert.Null(AutomaticMemberSample.Resolve(Applied(p),p.Nodes[0].Id,DateTimeOffset.UnixEpoch));
    }

    [Fact]
    public void ArbitraryGroupNameIsNotAnEligibleControllerPath()
    {
        var bad = Profile("../proxies/DEFAULT/delay");
        Assert.Null(DefaultAutomaticExit.Capture(bad,[bad]));
        var good = Profile();
        Assert.Null(DefaultAutomaticExit.Capture(good,[good,bad]));
    }

    [Fact]
    public async Task BrokerOperationCannotSpecifyAPathOrQueryAnUnownedController()
    {
        using var wire = new MemoryStream();
        await BrokerWire.WriteAsync<BrokerRequest>(wire,new BrokerDefaultAutomaticMember(7),CancellationToken.None);
        var payload = System.Text.Encoding.UTF8.GetString(wire.ToArray().AsSpan(8));
        using var parsed = JsonDocument.Parse(payload);
        Assert.Equal(new[]{"id","operation"},parsed.RootElement.EnumerateObject().Select(p=>p.Name).Order(StringComparer.Ordinal).ToArray());
        Assert.Equal("default-auto-member",parsed.RootElement.GetProperty("operation").GetString());
        var injected = System.Text.Encoding.UTF8.GetBytes(payload[..^1] + ",\"group\":\"DEFAULT/delay\"}");
        var header = new byte[8];
        System.Buffers.Binary.BinaryPrimitives.WriteInt32BigEndian(header,BrokerWire.Version);
        System.Buffers.Binary.BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(4),injected.Length);
        using var bad = new MemoryStream([..header,..injected]);
        await Assert.ThrowsAsync<JsonException>(()=>BrokerWire.ReadAsync<BrokerRequest>(bad,CancellationToken.None));
        await using var session = new BrokerSession("not-created","not-launched","not-used");
        await Assert.ThrowsAsync<IOException>(()=>session.HandleAsync(new BrokerDefaultAutomaticMember(7),CancellationToken.None));
    }

    [Theory]
    [InlineData("automatic")]
    [InlineData("fixed")]
    [InlineData("chain")]
    [InlineData("direct")]
    public void RealRuntimeBuilderBindsOnlyTheActualDefaultAutomaticPlan(string mode)
    {
        using var importer = new SubscriptionImporter();
        const string yaml = "proxies: [{name: fixture-a, type: http, server: 127.0.0.1, port: 4}, {name: fixture-b, type: http, server: 127.0.0.1, port: 5}]";
        var profile = importer.ImportText("one","inline://one",yaml);
        var other = importer.ImportText("two","inline://two",yaml);
        var root = Path.Combine(Path.GetTempPath(),"weave-auto-member-" + Guid.NewGuid().ToString("N"));
        var settings = new WindowsNetworkOptions { EnableTun=false, ChinaDirect=false,
            RoutingMode=mode=="direct" ? RoutingMode.Direct : RoutingMode.Rule,
            ChainEntrySubscriptionId=mode=="chain" ? other.Id : null,
            ChainEntryNodeId=mode=="chain" ? other.Nodes[0].Id : null };
        try
        {
            var bundle = new MihomoConfigBuilder().Build([profile,other],
                [new WindowsAppRoute { ProcessName="fixture.exe", DisplayName="Fixture", Target=RouteTarget.Automatic(other.Id) }],
                profile.Id, mode is "fixed" or "chain" ? profile.Nodes[0].Id : null,settings,root);
            if (mode!="automatic")
            {
                Assert.Null(bundle.DefaultAutomaticExit);
                return;
            }
            var plan = Assert.IsType<DefaultAutomaticExit>(bundle.DefaultAutomaticExit);
            Assert.Equal(bundle.RequiredSelections["DEFAULT"],plan.Group);
            var group1 = "sub-" + profile.Id + "-auto";
            var group2 = "sub-" + other.Id + "-auto";
            using var selector = JsonDocument.Parse(Selector(group1,JsonSerializer.Serialize(new[]{group1,group2})));
            var prefix = MihomoConfigBuilder.NodePrefix(profile.Id);
            using var members = JsonDocument.Parse(Members(prefix+profile.Nodes[1].RawName,
                JsonSerializer.Serialize(profile.Nodes.Select(n => prefix+n.RawName)),name:group1));
            Assert.True(plan.MatchesDefault(selector.RootElement));
            Assert.Equal(profile.Nodes[1].Id, plan.ReadMember(members.RootElement));
            Assert.Contains(group1,File.ReadAllText(bundle.ConfigPath));
        }
        finally { if (Directory.Exists(root)) Directory.Delete(root,true); }
    }

    private static DashboardExitView Applied(SubscriptionRecord p) =>
        new(DashboardExitSelection.Capture(RoutingMode.Rule,false,[p],p.Id,null),DashboardExitSource.Applied);

    private sealed class Handler(params string[] bodies) : HttpMessageHandler
    {
        public List<string> Paths { get; } = [];
        public HttpStatusCode Status { get; init; } = HttpStatusCode.OK;
        public Action? During { get; init; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Assert.Equal(HttpMethod.Get, request.Method);
            Assert.Equal("http",request.RequestUri!.Scheme);
            Assert.Equal("127.0.0.1",request.RequestUri.Host);
            Assert.Equal(31002,request.RequestUri.Port);
            Assert.Equal("", request.RequestUri.Query);
            Assert.Equal("Bearer",request.Headers.Authorization?.Scheme);
            Assert.Equal("test-only-local-token",request.Headers.Authorization?.Parameter);
            var body = bodies[Paths.Count]; Paths.Add(request.RequestUri.AbsolutePath);
            During?.Invoke(); cancellationToken.ThrowIfCancellationRequested();
            return Task.FromResult(new HttpResponseMessage(Status) { Content = new StringContent(body) });
        }
    }
}
