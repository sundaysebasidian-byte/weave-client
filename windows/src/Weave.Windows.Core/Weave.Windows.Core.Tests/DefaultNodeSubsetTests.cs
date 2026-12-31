using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using Weave.Windows.TestFixtures;

namespace Weave.Windows.Core.Tests;

[Collection("Native data path")]
public sealed class DefaultNodeSubsetTests
{
    private static SubscriptionRecord Source(string id, params string[] names) => new()
    {
        Id=id,Name=id,Source="synthetic",Payload="",ProviderYaml="",
        Nodes=names.Select(name=>new ProxyNode {Id=name,Name=name,RawName=name,Protocol="http"}).ToList()
    };

    [Fact]
    public void StoredGroupsAreIndependentBoundedAndNeverExpandedAfterRefresh()
    {
        var a=Source("a","first","second","third");
        var b=Source("b","fourth","fifth","sixth");
        var store=DefaultNodeSubset.Update("","a",["third","second"]);
        store=DefaultNodeSubset.Update(store,"b",["fourth","sixth"]);
        Assert.Equal(new[]{"third","second"},DefaultNodeSubset.ForProfile(store,"a"));
        Assert.Equal(new[]{"fourth","sixth"},DefaultNodeSubset.ForProfile(store,"b"));
        var options=new WindowsNetworkOptions{DefaultGroupNodeIds=DefaultNodeSubset.ForProfile(store,"a")};
        // Provider order, not click order, remains the fallback priority.
        Assert.Equal(new[]{"second","third"},DefaultNodeSubset.Validate(a,null,options).Select(n=>n.Id));
        Assert.Throws<InvalidDataException>(()=>DefaultNodeSubset.Validate(Source("a","first","third"),null,options));
        Assert.Throws<InvalidDataException>(()=>DefaultNodeSubset.Validate(a,"second",options));
        Assert.Throws<InvalidDataException>(()=>DefaultNodeSubset.Validate(a,null,options with { RoutingMode=RoutingMode.Direct }));
        Assert.Throws<InvalidDataException>(()=>DefaultNodeSubset.Validate(a,null,options with { ChainEntrySubscriptionId="b",ChainEntryNodeId="fourth" }));
        store=DefaultNodeSubset.Update(store,"a",[]);
        Assert.Empty(DefaultNodeSubset.ForProfile(store,"a"));
        Assert.Equal(new[]{"fourth","sixth"},DefaultNodeSubset.ForProfile(store,"b"));
        foreach(var invalid in new[]{"[]","{\"a\":[\"first\",\"first\"]}","{\"a\":[\"first\"]}",
            "{\"a\":[\"first\",\"second\"],\"a\":[\"third\",\"fourth\"]}",
            "{\"a\":[\"first\",\"x / injected\"]}"})
            Assert.Throws<InvalidDataException>(()=>DefaultNodeSubset.ForProfile(invalid,"a"));
    }

    [Fact]
    public async Task AbsentSubsetKeepsWireShapeAndExactRosterRejectsAnUnselectedMember()
    {
        using var stream=new MemoryStream();
        var ordinary=BrokerProfile.FromLocal([],[],null,null,new(){RoutingMode=RoutingMode.Direct});
        await BrokerWire.WriteAsync(stream,ordinary,default);
        Assert.DoesNotContain("defaultGroupNodeIds",Encoding.UTF8.GetString(stream.ToArray()[8..]));
        var profile=Source("a","first","second","third");
        var subset=DefaultNodeSubset.Validate(profile,null,new(){DefaultGroupNodeIds=["second","third"]});
        var group=Assert.IsType<DefaultAutomaticExit>(DefaultAutomaticExit.Capture(profile,[profile],subset));
        Assert.Equal(DefaultNodeSubset.GroupName,group.Group);
        using var selector=JsonDocument.Parse("""{"name":"DEFAULT","type":"Selector","now":"WEAVE-DEFAULT-SUBSET","all":["WEAVE-DEFAULT-SUBSET"]}""");
        Assert.True(group.MatchesDefault(selector.RootElement));
        using var member=JsonDocument.Parse("""{"name":"WEAVE-DEFAULT-SUBSET","type":"Fallback","now":"weave-a::second","all":["weave-a::second","weave-a::third"],"fixed":""}""");
        Assert.Equal("second",group.ReadMember(member.RootElement));
        using var bad=JsonDocument.Parse("""{"name":"WEAVE-DEFAULT-SUBSET","type":"Fallback","now":"weave-a::first","all":["weave-a::first","weave-a::third"],"fixed":""}""");
        Assert.Null(group.ReadMember(bad.RootElement));
        var applied=DashboardExitSelection.Capture(RoutingMode.Rule,false,[profile],profile.Id,null) with {SubsetMemberIds=["second","third"]};
        var view=new DashboardExitView(applied,DashboardExitSource.Applied);
        Assert.Null(AutomaticMemberSample.Resolve(view,"first",DateTimeOffset.UtcNow));
        Assert.Equal("second",AutomaticMemberSample.Resolve(view,"second",DateTimeOffset.UtcNow)?.Name);
    }

    [Fact]
    public async Task PinnedNativeDefaultGroupRoutesOnlyItsTwoRealSyntheticMembers()
    {
        if(Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not {Length:>0} executable)return;
        const string target="weave-subset.invalid:80";
        using var budget=new CancellationTokenSource(TimeSpan.FromSeconds(40));
        using var first=new TcpListener(IPAddress.Loopback,0);
        using var second=new TcpListener(IPAddress.Loopback,0);
        using var third=new TcpListener(IPAddress.Loopback,0);
        first.Start(); second.Start(); third.Start();
        int excludedTarget=0;
        var wireA=SyntheticUpstream.ServeAsync(first,budget.Token,target,"excluded",
            header=>{if(header.StartsWith("CONNECT "+target+" ",StringComparison.Ordinal))Interlocked.Increment(ref excludedTarget);});
        var wireB=SyntheticUpstream.ServeAsync(second,budget.Token,target,"second");
        var wireC=SyntheticUpstream.ServeAsync(third,budget.Token,target,"third");
        int Port(TcpListener l)=>((IPEndPoint)l.LocalEndpoint).Port;
        using var importer=new SubscriptionImporter();
        var profile=importer.ImportText("subset","inline://synthetic-subset",
            $"proxies:\n- {{name: first, type: http, server: 127.0.0.1, port: {Port(first)}}}\n"+
            $"- {{name: second, type: http, server: 127.0.0.1, port: {Port(second)}}}\n"+
            $"- {{name: third, type: http, server: 127.0.0.1, port: {Port(third)}}}\n");
        var ids=profile.Nodes.Skip(1).Select(n=>n.Id).ToArray();
        var opts=new WindowsNetworkOptions{EnableTun=false,Ipv6Enabled=false,RoutingMode=RoutingMode.Rule,ChinaDirect=false,
            AutomaticStrategy=AutomaticStrategy.Failover,DefaultGroupNodeIds=ids};
        var route=new WindowsAppRoute{DisplayName="Unrelated app",ProcessName="unrelated.exe",Target=RouteTarget.Automatic(profile.Id)};
        var root=Path.Combine(Path.GetTempPath(),"weave-subset-native-"+Guid.NewGuid().ToString("N"));
        try
        {
            var broker=BrokerProfile.FromLocal([profile],[route],profile.Id,null,opts);
            using var stream=new MemoryStream();await BrokerWire.WriteAsync(stream,broker,budget.Token);stream.Position=0;
            var decoded=Assert.IsType<BrokerProfile>(await BrokerWire.ReadAsync<BrokerProfile>(stream,budget.Token));
            Assert.Equal(ids,decoded.Settings.DefaultGroupNodeIds);
            var service=decoded.Build(Path.Combine(root,"service"),"");
            var local=new MihomoConfigBuilder().Build([profile],[route],profile.Id,null,opts,Path.Combine(root,"local"));
            var names=profile.Nodes.Skip(1).Select(n=>MihomoConfigBuilder.NodePrefix(profile.Id)+n.RawName).ToArray();
            foreach(var config in new[]{service,local})
            {
                Assert.Equal(DefaultNodeSubset.GroupName,config.RequiredSelections["DEFAULT"]);
                Assert.Equal(names,config.RequiredGroupMembers[DefaultNodeSubset.GroupName]);
                string yaml=File.ReadAllText(config.ConfigPath);
                Assert.Contains("name: '"+MihomoConfigBuilder.AutomaticGroup(profile)+"'",yaml); // other routes retained
                Assert.Contains("name: '"+DefaultNodeSubset.GroupName+"'",yaml);
                await using var parser=new MihomoProcess(executable);
                var result=await parser.ValidateConfigAsync(config,budget.Token);
                Assert.True(result.IsValid,result.Diagnostics);
            }
            await using var process=new MihomoProcess(executable);
            await process.StartAsync(local,budget.Token); // real controller checks exact live subset member roster
            using var handler=new SocketsHttpHandler{UseProxy=true,Proxy=new WebProxy($"http://127.0.0.1:{local.MixedPort}")};
            using var http=new HttpClient(handler);
            var data=await http.GetStringAsync("http://weave-subset.invalid/check",budget.Token);
            Assert.Contains(data,new[]{"second","third"});
            Assert.Equal(0,Volatile.Read(ref excludedTarget));
            Assert.Equal(profile.Nodes.Single(n=>n.RawName==data).Id,await process.ReadDefaultAutomaticMemberAsync(budget.Token));
            await process.StopAsync(budget.Token);
        }
        finally
        {
            budget.Cancel();first.Stop();second.Stop();third.Stop();
            await ((Task)Task.WhenAll(wireA,wireB,wireC)).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
            await NativeSessionCleanup.DeleteAsync(root);
        }
    }
}
