using System.Net;
using System.Net.Sockets;
using Weave.Windows.TestFixtures;

namespace Weave.Windows.Core.Tests;

[Collection("Native data path")]
public sealed class NamedExitGroupRuntimeTests
{
    [Fact]
    public async Task NamedDefaultAndWebsiteGroupUseDistinctActualSyntheticExitsAndRejectUnselectedMembers()
    {
        if(Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not {Length:>0} executable)return;
        const string defaultHost="weave-named-default.invalid";
        const string ruleHost="weave-named-rule.invalid";
        using var budget=new CancellationTokenSource(TimeSpan.FromSeconds(45));
        using var a=new TcpListener(IPAddress.Loopback,0);
        using var b=new TcpListener(IPAddress.Loopback,0);
        using var excluded=new TcpListener(IPAddress.Loopback,0);
        a.Start();b.Start();excluded.Start();
        int bad=0;
        var wireA=SyntheticUpstream.ServeAsync(a,budget.Token,ruleHost+":80","route-A");
        var wireB=SyntheticUpstream.ServeAsync(b,budget.Token,defaultHost+":80","default-B");
        var wireC=SyntheticUpstream.ServeAsync(excluded,budget.Token,defaultHost+":80","excluded-C",
            header=>{if(header.StartsWith("CONNECT "+defaultHost+":80 ",StringComparison.Ordinal)||
                       header.StartsWith("CONNECT "+ruleHost+":80 ",StringComparison.Ordinal))Interlocked.Increment(ref bad);});
        static int Port(TcpListener l)=>((IPEndPoint)l.LocalEndpoint).Port;
        using var importer=new SubscriptionImporter();
        var p=importer.ImportText("provider-a","inline://named-a",
            $"proxies:\n- {{name: A, type: http, server: 127.0.0.1, port: {Port(a)}}}\n"+
            $"- {{name: C, type: http, server: 127.0.0.1, port: {Port(excluded)}}}\n");
        var q=importer.ImportText("provider-b","inline://named-b",
            $"proxies:\n- {{name: B, type: http, server: 127.0.0.1, port: {Port(b)}}}\n");
        var nodeA=NamedExitMember.Node(p.Id,p.Nodes.Single(n=>n.RawName=="A").Id);
        var nodeB=NamedExitMember.Node(q.Id,q.Nodes.Single(n=>n.RawName=="B").Id);
        var groupA=new NamedExitGroup(NamedExitGroupGraph.NewId(),"Named A",NamedExitStrategy.Select,[nodeA],nodeA);
        var groupB=new NamedExitGroup(NamedExitGroupGraph.NewId(),"Named B",NamedExitStrategy.Select,[nodeB],nodeB);
        var groupFailover=new NamedExitGroup(NamedExitGroupGraph.NewId(),"Fallback",NamedExitStrategy.Failover,[nodeA,nodeB]);
        var chooseB=NamedExitMember.Group(groupB.Id);
        var defaultGroup=new NamedExitGroup(NamedExitGroupGraph.NewId(),"Default nested",NamedExitStrategy.Select,
            [NamedExitMember.Group(groupFailover.Id),chooseB],chooseB);
        var selected=NamedExitGroupGraph.SelectionId(defaultGroup.Id);
        var opts=new WindowsNetworkOptions{EnableTun=false,Ipv6Enabled=false,ChinaDirect=false,UseSystemProxy=false,
            NamedGroups=[groupA,groupB,groupFailover,defaultGroup],
            Services=[new(ServiceRoutes.NewId(),"Named rule",ruleHost,RouteTarget.NamedGroup(groupA.Id))]};
        var root=Path.Combine(Path.GetTempPath(),"weave-authored-native-"+Guid.NewGuid().ToString("N"));
        try
        {
            var broker=BrokerProfile.FromLocal([p,q],[],selected,null,opts);
            using var stream=new MemoryStream();await BrokerWire.WriteAsync(stream,broker,budget.Token);stream.Position=0;
            var decoded=Assert.IsType<BrokerProfile>(await BrokerWire.ReadAsync<BrokerProfile>(stream,budget.Token));
            Assert.Equal(4,decoded.Settings.NamedGroups!.Length);
            Assert.All(decoded.Settings.NamedGroups,g=>Assert.Equal(g.Id,g.Name));
            var service=decoded.Build(Path.Combine(root,"service"),"");
            var local=new MihomoConfigBuilder().Build([p,q],[],selected,null,opts,Path.Combine(root,"local"));
            string name=NamedExitGroupGraph.RuntimeGroup(defaultGroup.Id);
            foreach(var config in new[]{service,local})
            {
                Assert.Equal(name,config.RequiredSelections["DEFAULT"]);
                Assert.Equal(new[]{name},config.RequiredOrderedGroupMembers["DEFAULT"]);
                Assert.Equal(new[]{NamedExitGroupGraph.RuntimeGroup(groupB.Id),NamedExitGroupGraph.RuntimeGroup(groupFailover.Id)},config.RequiredOrderedGroupMembers[name]);
                Assert.Contains("DOMAIN-SUFFIX,"+ruleHost+","+NamedExitGroupGraph.RuntimeGroup(groupA.Id),File.ReadAllText(config.ConfigPath));
                Assert.DoesNotContain(config.RequiredOrderedGroupMembers.Values.SelectMany(x=>x),x=>x.Contains("::C",StringComparison.Ordinal));
                await using var parser=new MihomoProcess(executable);
                var result=await parser.ValidateConfigAsync(config,budget.Token);
                Assert.True(result.IsValid,result.Diagnostics);
            }
            await using var process=new MihomoProcess(executable);
            await process.StartAsync(local,budget.Token);
            using var handler=new SocketsHttpHandler{UseProxy=true,Proxy=new WebProxy($"http://127.0.0.1:{local.MixedPort}")};
            using var client=new HttpClient(handler);
            Assert.Equal("default-B",await client.GetStringAsync("http://"+defaultHost+"/check",budget.Token));
            Assert.Equal("route-A",await client.GetStringAsync("http://"+ruleHost+"/check",budget.Token));
            Assert.Equal(0,Volatile.Read(ref bad));
            await process.StopAsync(budget.Token);
            var disappeared=importer.ImportText("provider-b","inline://named-b",
                $"proxies:\n- {{name: Changed, type: http, server: 127.0.0.1, port: {Port(b)}}}\n");
            Assert.Throws<InvalidDataException>(()=>new MihomoConfigBuilder().Build([p,disappeared],[],selected,null,opts,Path.Combine(root,"missing")));
            Assert.False(Directory.Exists(Path.Combine(root,"missing")));
        }
        finally
        {
            budget.Cancel();a.Stop();b.Stop();excluded.Stop();
            await ((Task)Task.WhenAll(wireA,wireB,wireC)).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing | ConfigureAwaitOptions.ContinueOnCapturedContext);
            await NativeSessionCleanup.DeleteAsync(root);
        }
    }
}
