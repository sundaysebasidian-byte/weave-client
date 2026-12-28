// QA-only: compile in a disposable hosted Windows copy, never the ordinary product or installer.
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Weave.Windows.TestFixtures;
using Xunit.Abstractions;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core.Tests;

[Collection("Native data path")]
public sealed class NativeAutoHealthQaTests(ITestOutputHelper output)
{
    private const string CoreSha = "CF894375DBC00AB6708C1314AC35BBD29059F4C37F315353AACA7F1A9C566DE6";
    private const string ProductUrl = "https://www.gstatic.com/generate_204";
    private const int Interval = 3; // test-only accelerated schedule; ordinary 180/300 remains unchanged.
    private static bool Requested => Environment.GetEnvironmentVariable("WEAVE_QA_AUTO_HEALTH") == "1";
    private static string RequireHostedCore()
    {
        if (!OperatingSystem.IsWindows() || Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true" ||
            Environment.GetEnvironmentVariable("RUNNER_OS") != "Windows" || Environment.GetEnvironmentVariable("GITHUB_RUN_ATTEMPT") != "1" ||
            Environment.GetEnvironmentVariable("GITHUB_REPOSITORY") != "sundaysebasidian-byte/weave-client")
            throw new InvalidOperationException("Isolated hosted Windows QA only.");
        var root = Environment.GetEnvironmentVariable("GITHUB_WORKSPACE");
        var core = Environment.GetEnvironmentVariable("WEAVE_TEST_CORE");
        if (string.IsNullOrWhiteSpace(root) || string.IsNullOrWhiteSpace(core) || !Path.IsPathFullyQualified(root) || !Path.IsPathFullyQualified(core))
            throw new InvalidOperationException("Exact hosted workspace and core required.");
        string expected=Path.GetFullPath(Path.Combine(root,"windows","src","Weave.Windows","runtime","mihomo.exe"));
        if (!string.Equals(Path.GetFullPath(core),expected,StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("Unexpected core path.");
        for (DirectoryInfo? p = new(Path.GetDirectoryName(expected)!); p is not null; p = p.Parent)
            if (!p.Exists || p.Attributes.HasFlag(FileAttributes.ReparsePoint))
                throw new InvalidOperationException("Unexpected core ancestry.");
        var f=new FileInfo(expected);
        if (!f.Exists || f.Length!=50132992 || f.Attributes.HasFlag(FileAttributes.ReparsePoint))
            throw new InvalidOperationException("Exact pinned core missing.");
        using var s=f.OpenRead();
        if (Convert.ToHexString(SHA256.HashData(s))!=CoreSha)
            throw new InvalidDataException("Pinned core bytes differ.");
        return expected;
    }
    private static YamlScalarNode Key(string x)=>new(x);
    private static YamlMappingNode Map(YamlMappingNode p,string n)=>(YamlMappingNode)p.Children[Key(n)];
    private static string Scalar(YamlMappingNode p,string n)=>((YamlScalarNode)p.Children[Key(n)]).Value!;
    private static void Set(YamlMappingNode p,string n,string v)=>p.Children[Key(n)]=new YamlScalarNode(v);
    private static YamlMappingNode Parse(string text)
    {
        var stream=new YamlStream();stream.Load(new StringReader(text));
        return (YamlMappingNode)Assert.Single(stream.Documents).RootNode;
    }
    private static IEnumerable<YamlMappingNode> Groups(YamlMappingNode root)=>
        ((YamlSequenceNode)root.Children[Key("proxy-groups")]).Children.Cast<YamlMappingNode>();
    private static string RestrictYaml(string text, string health, string dns, int expectedProviders)
    {
        var uri=new Uri(health,UriKind.Absolute);
        if (uri.Scheme!="http" || uri.Host!="127.0.0.1" || uri.Port is <=0 or >65535 ||
            !uri.AbsolutePath.StartsWith("/health-",StringComparison.Ordinal) || !string.IsNullOrEmpty(uri.Query) ||
            !string.IsNullOrEmpty(uri.UserInfo) || dns.Split(':').Length!=2 || !IPAddress.TryParse(dns.Split(':')[0],out var addr) ||
            !addr.Equals(IPAddress.Loopback) || !int.TryParse(dns.Split(':').Last(),out int port) || port is <=0 or >65535)
            throw new InvalidDataException("Not an exact owned loopback QA destination.");
        var root=Parse(text);Assert.Equal("false",Scalar(root,"geo-auto-update"));
        Assert.Equal("false",Scalar(root,"allow-lan"));Assert.Equal("127.0.0.1",Scalar(root,"bind-address"));
        Assert.Equal("rule",Scalar(root,"mode"));Assert.False(root.Children.ContainsKey(Key("tun")));
        var providers=Map(root,"proxy-providers");Assert.Equal(expectedProviders,providers.Children.Count);
        foreach(var entry in providers.Children)
        {
            var provider=(YamlMappingNode)entry.Value;
            Assert.Equal("file",Scalar(provider,"type"));
            var node=Map(provider,"health-check");
            Assert.Equal(ProductUrl,Scalar(node,"url"));Assert.Equal("204",Scalar(node,"expected-status"));
            Assert.Equal("true",Scalar(node,"lazy"));
            Assert.Equal(Scalar(node,"enable")=="true"?"180":"300",Scalar(node,"interval"));
            Assert.Contains(Scalar(node,"enable"),new[]{"true","false"});
            Set(node,"url",health);Set(node,"interval",Interval.ToString(CultureInfo.InvariantCulture));
        }
        var auto=Groups(root).Where(x=>Scalar(x,"type")=="url-test").ToArray();
        Assert.Equal(expectedProviders,auto.Length);
        foreach(var group in auto)
        {
            Assert.Equal(ProductUrl,Scalar(group,"url"));Assert.Equal("204",Scalar(group,"expected-status"));
            Assert.Equal("180",Scalar(group,"interval"));Assert.Equal("true",Scalar(group,"lazy"));
            Set(group,"url",health);Set(group,"interval",Interval.ToString(CultureInfo.InvariantCulture));
        }
        var dn=Map(root,"dns");
        foreach(var n in new[]{"default-nameserver","nameserver","proxy-server-nameserver"})
            dn.Children[Key(n)]=new YamlSequenceNode(new YamlScalarNode(dns));
        // Preserve product groups/selection, use only literal loopback destinations.
        // No host/system DNS or proxy change. Every health and data CONNECT is handled by our local peer.
        using var writer=new StringWriter(CultureInfo.InvariantCulture);
        new YamlStream(new YamlDocument(root)).Save(writer,assignAnchors:false);
        var result=writer.ToString();Assert.DoesNotContain("gstatic.com",result,StringComparison.OrdinalIgnoreCase);
        var urls=System.Text.RegularExpressions.Regex.Matches(result,@"https?://[^\s'""\]\},]+").Select(m=>m.Value).ToArray();
        Assert.Equal(2*expectedProviders,urls.Length);Assert.All(urls,u=>Assert.Equal(health,u));
        return result;
    }
    private static string OwnedSessionRoot(string prefix,string nonce)
    {
        string? temp=Environment.GetEnvironmentVariable("RUNNER_TEMP");
        if(string.IsNullOrWhiteSpace(temp)||!Path.IsPathFullyQualified(temp))throw new InvalidOperationException("Exact hosted temp root required.");
        var full=Path.GetFullPath(temp);
        for(DirectoryInfo? p=new(full);p is not null;p=p.Parent)
            if(!p.Exists||p.Attributes.HasFlag(FileAttributes.ReparsePoint))throw new InvalidOperationException("Invalid hosted temp ancestry.");
        var result=Path.Combine(full,prefix+nonce);
        if(Directory.Exists(result)||File.Exists(result))throw new IOException("Preexisting owned test root.");
        return result;
    }
    private static void VerifyOwnedProviderFiles(RuntimeBundle bundle, Dictionary<string,(string Name,int Port)[]> expected)
    {
        var root=Path.GetFullPath(bundle.Directory);
        var providerRoot=Path.Combine(root,"providers");
        Assert.True(Directory.Exists(providerRoot));
        Assert.Equal(FileAttributes.Directory,File.GetAttributes(providerRoot)&(FileAttributes.Directory|FileAttributes.ReparsePoint));
        Assert.Equal(expected.Keys.OrderBy(x=>x).ToArray(),Directory.EnumerateFiles(providerRoot,"*",SearchOption.TopDirectoryOnly).Select(x=>Path.GetFileNameWithoutExtension(x)).OrderBy(x=>x).ToArray());
        Assert.Empty(Directory.EnumerateDirectories(providerRoot));
        foreach(var (name,nodes) in expected)
        {
            var file=Path.Combine(providerRoot,name+".yaml");var f=new FileInfo(file);
            Assert.True(f.Exists&&f.Length is >0 and <=65536&&!f.Attributes.HasFlag(FileAttributes.ReparsePoint));
            var parsed=Parse(File.ReadAllText(file));var providers=(YamlSequenceNode)parsed.Children[Key("proxies")];
            Assert.Equal(nodes.Length,providers.Children.Count);
            foreach(var node in providers.Children.Cast<YamlMappingNode>())
            {
                Assert.Equal(new[]{"name","port","server","type"},node.Children.Keys.Cast<YamlScalarNode>().Select(x=>x.Value!).OrderBy(x=>x).ToArray());
                Assert.Equal("127.0.0.1",Scalar(node,"server"));Assert.Equal("http",Scalar(node,"type"));
                var spec=Assert.Single(nodes,x=>x.Name==Scalar(node,"name"));
                Assert.Equal(spec.Port.ToString(CultureInfo.InvariantCulture),Scalar(node,"port"));
            }
        }
    }
    private static SubscriptionRecord Import(SubscriptionImporter importer,string name,params (string Name,int Port)[] peers)=>
        importer.ImportText(name,"inline://fixture-"+name,"proxies:\n"+string.Concat(peers.Select(x=>$"- {{name: {x.Name}, type: http, server: 127.0.0.1, port: {x.Port}}}\n")));
    private static string ActualYaml(SubscriptionRecord[] records, WindowsAppRoute[] routes, SubscriptionRecord selected,string? node,WindowsNetworkOptions options)
    {
        var active=options.RoutingMode==RoutingMode.Rule?routes:[];
        var required=MihomoConfigBuilder.RequiredSubscriptions(records,active,selected.Id,options);
        var method=typeof(MihomoConfigBuilder).GetMethod("BuildYaml",BindingFlags.Static|BindingFlags.NonPublic)!;
        return Assert.IsType<string>(method.Invoke(null,[required,required.ToDictionary(r=>r.Id,StringComparer.Ordinal),active,selected,node,options,30101,30102,"owned-fixture"]));
    }
    private static WindowsNetworkOptions Options()=>new(){EnableTun=false,Ipv6Enabled=false,ChinaDirect=false,RoutingMode=RoutingMode.Rule};
    private static WindowsAppRoute FixedRoute(SubscriptionRecord r)=>new(){ProcessName="never-weave-fixture.exe",DisplayName="fixture",Target=RouteTarget.Fixed(r.Id,r.Nodes[0].Id)};

    [Fact]
    public void LocalHealthRewritePreservesExactEnabledStatusAndProviderGroupIdentity()
    {
        using var importer=new SubscriptionImporter();
        var a=Import(importer,"auto",("bad",30110),("good",30111));var b=Import(importer,"fixed",("fixed",30112));
        var old=ActualYaml([a,b],[FixedRoute(b)],a,null,Options());
        var health="http://127.0.0.1:30120/health-pure";
        var rewritten=RestrictYaml(old,health,"127.0.0.1:30121",2);
        var root=Parse(rewritten);var providers=Map(root,"proxy-providers");
        Assert.Equal("true",Scalar(Map(Map(providers,"provider-"+a.Id),"health-check"),"enable"));
        Assert.Equal("false",Scalar(Map(Map(providers,"provider-"+b.Id),"health-check"),"enable"));
        Assert.All(Groups(root).Where(x=>Scalar(x,"type")=="url-test"),x=>{Assert.Equal("204",Scalar(x,"expected-status"));Assert.Equal("3",Scalar(x,"interval"));});
        Assert.Throws<InvalidDataException>(()=>RestrictYaml(old,"https://127.0.0.1:30120/health-pure","127.0.0.1:30121",2));
        Assert.Throws<InvalidDataException>(()=>RestrictYaml(old,"http://192.0.2.1:30120/health-pure","127.0.0.1:30121",2));
        Assert.Throws<InvalidDataException>(()=>RestrictYaml(old,health,"192.0.2.1:30121",2));
        var tmp=Directory.CreateTempSubdirectory("weave-health-owned-pure-");
        try
        {
            var provider=Path.Combine(tmp.FullName,"providers");Directory.CreateDirectory(provider);
            var file=Path.Combine(provider,"provider-fixture.yaml");
            var bundle=new RuntimeBundle{Directory=tmp.FullName,ConfigPath="",MixedPort=0,ControllerPort=0,ControllerSecret="fixture"};
            var spec=new Dictionary<string,(string Name,int Port)[]>{{"provider-fixture",[("good",30111)]}};
            File.WriteAllText(file,ProxyProviderSecurity.Validate(Import(importer,"fixture",("good",30111))));
            VerifyOwnedProviderFiles(bundle,spec);
            File.WriteAllText(file,"proxies:\n- {name: good, type: http, server: 192.0.2.1, port: 30111}\n");
            Assert.ThrowsAny<Xunit.Sdk.XunitException>(()=>VerifyOwnedProviderFiles(bundle,spec));
        }
        finally{tmp.Delete(recursive:true);}
    }
    private sealed record Witness(string Node,string Kind,int Status,long Tick);
    private sealed class Peer : IAsyncDisposable
    {
        private readonly TcpListener listener=new(IPAddress.Loopback,0);
        private readonly CancellationTokenSource stop;
        private readonly Task loop;
        private readonly string node,authority,healthPath,dataPath,body;
        private readonly int status;
        private readonly ConcurrentQueue<Witness> records=new();
        public int Port=>((IPEndPoint)listener.LocalEndpoint).Port;
        public Witness[] Records=>records.ToArray();
        public Peer(string node,int status,string authority,string nonce,CancellationToken token)
        {
            this.node=node;this.status=status;this.authority=authority;
            healthPath="/health-"+nonce;dataPath="/data-"+nonce;body="weave-"+node+"-"+nonce;
            stop=CancellationTokenSource.CreateLinkedTokenSource(token);listener.Start();loop=RunAsync(stop.Token);
        }
        private async Task RunAsync(CancellationToken token)
        {
            while(!token.IsCancellationRequested)
            {
                using var conn=await listener.AcceptTcpClientAsync(token);
                using var limit=CancellationTokenSource.CreateLinkedTokenSource(token);
                limit.CancelAfter(TimeSpan.FromSeconds(4));
                var stream=conn.GetStream();var ct=limit.Token;
                var header=await SyntheticUpstream.ReadHeaderAsync(stream,ct,true);
                if(header.Length==0)continue; // existing readiness TCP-only probe is not health evidence.
                Assert.Equal("CONNECT "+authority+" HTTP/1.1",header.Split("\r\n")[0]);
                await stream.WriteAsync("HTTP/1.1 200 Connection established\r\n\r\n"u8.ToArray(),ct);
                string request=await SyntheticUpstream.ReadHeaderAsync(stream,ct);
                string line=request.Split("\r\n")[0];
                if(line=="HEAD "+healthPath+" HTTP/1.1")
                {
                    if(status==204)await Task.Delay(120,ct); // accepted node intentionally slower than rejected node.
                    var message=status==204?"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n":
                        "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    await stream.WriteAsync(Encoding.ASCII.GetBytes(message),ct);
                    records.Enqueue(new(node,"health",status,Stopwatch.GetTimestamp()));
                }
                else if(line=="GET "+dataPath+" HTTP/1.1")
                {
                    await stream.WriteAsync(Encoding.ASCII.GetBytes($"HTTP/1.1 200 OK\r\nContent-Length: {body.Length}\r\nConnection: close\r\n\r\n{body}"),ct);
                    records.Enqueue(new(node,"data",200,Stopwatch.GetTimestamp()));
                }
                else throw new InvalidDataException("Unexpected synthetic peer request; no forwarding.");
            }
        }
        public void RequireRunning()=>Assert.False(loop.IsCompleted,"Synthetic peer closed early.");
        public async ValueTask DisposeAsync()
        {
            stop.Cancel();try {await loop.WaitAsync(TimeSpan.FromSeconds(5));}
            catch(OperationCanceledException) when(stop.IsCancellationRequested){}
            finally{listener.Stop();stop.Dispose();}
        }
    }
    private sealed record Health(bool Alive,int Hist,DateTimeOffset Last,int Delay);
    private static string NodeName(SubscriptionRecord record,string raw)=>MihomoConfigBuilder.NodePrefix(record.Id)+raw;
    private static async Task<JsonDocument> GetAsync(HttpClient c,string path,CancellationToken ct)
    {
        using var r=await c.GetAsync(path,HttpCompletionOption.ResponseHeadersRead,ct);r.EnsureSuccessStatusCode();
        await r.Content.LoadIntoBufferAsync(262144,ct);
        return JsonDocument.Parse(await r.Content.ReadAsByteArrayAsync(ct));
    }
    private static Health? ReadHealth(JsonElement all,string provider,string node,string url)
    {
        var p=all.GetProperty("providers").GetProperty(provider).GetProperty("proxies").EnumerateArray()
            .Single(x=>x.GetProperty("name").GetString()==node);
        var extra=p.GetProperty("extra");
        Assert.Equal(JsonValueKind.Object,extra.ValueKind);
        Assert.All(extra.EnumerateObject(),x=>Assert.Equal(url,x.Name)); // no other test URL may have been used
        if(!extra.TryGetProperty(url,out var h))return null;
        var history=h.GetProperty("history");
        Assert.True(history.GetArrayLength()>0);
        var last=history[history.GetArrayLength()-1];
        return new(h.GetProperty("alive").GetBoolean(),history.GetArrayLength(),
            last.GetProperty("time").GetDateTimeOffset(),last.GetProperty("delay").GetInt32());
    }
    private static async Task<string> SendDataAsync(int port,string authority,string nonce,CancellationToken ct)
    {
        using var c=new TcpClient();await c.ConnectAsync(IPAddress.Loopback,port,ct);var s=c.GetStream();
        await s.WriteAsync(Encoding.ASCII.GetBytes($"CONNECT {authority} HTTP/1.1\r\nHost: {authority}\r\n\r\n"),ct);
        Assert.StartsWith("HTTP/1.1 200",await SyntheticUpstream.ReadHeaderAsync(s,ct));
        await s.WriteAsync(Encoding.ASCII.GetBytes($"GET /data-{nonce} HTTP/1.1\r\nHost: {authority}\r\nConnection: close\r\n\r\n"),ct);
        var h=await SyntheticUpstream.ReadHeaderAsync(s,ct);Assert.StartsWith("HTTP/1.1 200",h);
        int len=int.Parse(h.Split("\r\n").Single(x=>x.StartsWith("Content-Length:",StringComparison.OrdinalIgnoreCase)).Split(':')[1].Trim(),CultureInfo.InvariantCulture);
        Assert.InRange(len,1,128);var body=new byte[len];await s.ReadExactlyAsync(body,ct);return Encoding.ASCII.GetString(body);
    }
    private static async Task WaitUntil(Func<Task<bool>> verify,TimeSpan time,CancellationToken ct)
    {
        long tick=Stopwatch.GetTimestamp();
        while(Stopwatch.GetElapsedTime(tick)<time)
        {
            ct.ThrowIfCancellationRequested();if(await verify())return;await Task.Delay(150,ct);
        }
        throw new TimeoutException("Bounded actual health observation not established.");
    }

    [Fact]
    public async Task HostedActualAutomaticInitialAndPeriodicHealthChooseGoodNodeAndDoNotProbeFixed()
    {
        if(!Requested)return; // explicit dedicated hosted driver requires the success sentinel, not this empty local row.
        string core=RequireHostedCore(),nonce=Guid.NewGuid().ToString("N");
        string? evidence=null;
        {
        using var deadline=new CancellationTokenSource(TimeSpan.FromSeconds(48));var ct=deadline.Token;
        using var sink=new TcpListener(IPAddress.Loopback,0);sink.Start();
        string authority=$"127.0.0.1:{((IPEndPoint)sink.LocalEndpoint).Port}";
        using var dns=new UdpClient(new IPEndPoint(IPAddress.Loopback,0));string dnsTarget=$"127.0.0.1:{((IPEndPoint)dns.Client.LocalEndPoint!).Port}";
        string url=$"http://{authority}/health-{nonce}";
        await using var bad=new Peer("bad",403,authority,nonce,ct);
        await using var good=new Peer("good",204,authority,nonce,ct);
        await using var fixedPeer=new Peer("fixed",204,authority,nonce,ct);
        using var importer=new SubscriptionImporter();
        var a=Import(importer,"auto",("bad",bad.Port),("good",good.Port));
        var f=Import(importer,"fixed",("fixed",fixedPeer.Port));
        var root=OwnedSessionRoot("weave-native-auto-health-",nonce);
        try
        {
            var bundle=new MihomoConfigBuilder().Build([a,f],[FixedRoute(f)],a.Id,null,Options(),root);
            VerifyOwnedProviderFiles(bundle,new(){{"provider-"+a.Id,[("bad",bad.Port),("good",good.Port)]},{"provider-"+f.Id,[("fixed",fixedPeer.Port)]}});
            File.WriteAllText(bundle.ConfigPath,RestrictYaml(File.ReadAllText(bundle.ConfigPath),url,dnsTarget,2));
            await using (var process=new MihomoProcess(core))
            {
                Assert.True((await process.ValidateConfigAsync(bundle,ct)).IsValid);
                await process.StartAsync(bundle,ct);
                using var handler=new SocketsHttpHandler{UseProxy=false,AllowAutoRedirect=false};
                using var client=new HttpClient(handler){BaseAddress=new Uri($"http://127.0.0.1:{bundle.ControllerPort}/"),Timeout=Timeout.InfiniteTimeSpan};
                client.DefaultRequestHeaders.Authorization=new AuthenticationHeaderValue("Bearer",bundle.ControllerSecret);
                Health? bh=null,gh=null,fh=null;
                async Task<bool> Snapshot()
                {
                    bad.RequireRunning();good.RequireRunning();fixedPeer.RequireRunning();
                    using var j=await GetAsync(client,"providers/proxies",ct);
                    bh=ReadHealth(j.RootElement,"provider-"+a.Id,NodeName(a,"bad"),url);
                    gh=ReadHealth(j.RootElement,"provider-"+a.Id,NodeName(a,"good"),url);
                    fh=ReadHealth(j.RootElement,"provider-"+f.Id,NodeName(f,"fixed"),url);
                    return bh is {Alive:false,Delay:0} && gh is {Alive:true,Delay:>0} && 
                      bad.Records.Any(x=>x.Kind=="health"&&x.Status==403) && good.Records.Any(x=>x.Kind=="health"&&x.Status==204);
                }
                await WaitUntil(Snapshot,TimeSpan.FromSeconds(9),ct);
                Assert.Null(fh);Assert.Empty(fixedPeer.Records);
                // Core's fast-node cache lasts 10s. Read-only group selection polling does not invoke /delay.
                await WaitUntil(async()=>{using var j=await GetAsync(client,"proxies/"+Uri.EscapeDataString("sub-"+a.Id+"-auto"),ct);
                    return j.RootElement.GetProperty("now").GetString()==NodeName(a,"good");},TimeSpan.FromSeconds(15),ct);
                Assert.True(await Snapshot());var beforeBad=bh!;var beforeGood=gh!;
                Assert.Equal("weave-good-"+nonce,await SendDataAsync(bundle.MixedPort,authority,nonce,ct));
                // Actual data touched the lazy provider. Require later actual per-URL health record and independent local peer status.
                await WaitUntil(async()=>await Snapshot() && bh!.Last>beforeBad.Last && gh!.Last>beforeGood.Last,TimeSpan.FromSeconds(8),ct);
                Assert.Equal("weave-good-"+nonce,await SendDataAsync(bundle.MixedPort,authority,nonce,ct));
                await WaitUntil(()=>Task.FromResult(good.Records.Count(x=>x.Kind=="data")==2),TimeSpan.FromSeconds(2),ct);
                Assert.Equal(2,good.Records.Count(x=>x.Kind=="data"));Assert.DoesNotContain(bad.Records,x=>x.Kind=="data");
                Assert.Null(fh);Assert.Empty(fixedPeer.Records);Assert.False(sink.Pending(),"Unexpected direct fallback into owned reject sink.");
                Assert.False(dns.Available>0,"Unexpected DNS for literal owned endpoints.");
                evidence=JsonSerializer.Serialize(new{initialBad=beforeBad,initialGood=beforeGood,
                    periodicBad=bh,periodicGood=gh,bad=bad.Records,good=good.Records,fixedHealth=fh,fixedRequests=fixedPeer.Records.Length,
                    actualGoodPayloadCount=2,ownedCoreSha=CoreSha,nonce},new JsonSerializerOptions{WriteIndented=false});
            }
        }
        finally{await NativeSessionCleanup.DeleteAsync(root);}
        } // actual core, owned peers, synthetic DNS and reject sink disposed before PASS.
        Assert.NotNull(evidence);output.WriteLine("NATIVE_AUTO_HEALTH_LOCAL "+evidence);
    }

    [Fact]
    public async Task HostedChainOnlyDoesNotStartProviderHealthSchedules()
    {
        if(!Requested)return;
        string core=RequireHostedCore(),nonce=Guid.NewGuid().ToString("N");
        string? evidence=null;
        {
            using var deadline=new CancellationTokenSource(TimeSpan.FromSeconds(25));var ct=deadline.Token;
            using var sink=new TcpListener(IPAddress.Loopback,0);sink.Start();
            string authority=$"127.0.0.1:{((IPEndPoint)sink.LocalEndpoint).Port}";
            using var dns=new UdpClient(new IPEndPoint(IPAddress.Loopback,0));
            string dnsTarget=$"127.0.0.1:{((IPEndPoint)dns.Client.LocalEndPoint!).Port}";
            string url=$"http://{authority}/health-{nonce}";
            await using var entry=new Peer("entry",204,authority,nonce,ct);
            await using var exit=new Peer("exit",204,authority,nonce,ct);
            using var importer=new SubscriptionImporter();
            var a=Import(importer,"entry",("entry",entry.Port));var b=Import(importer,"exit",("exit",exit.Port));
            var options=new WindowsNetworkOptions{EnableTun=false,Ipv6Enabled=false,ChinaDirect=false,
                RoutingMode=RoutingMode.Global,ChainEntrySubscriptionId=a.Id,ChainEntryNodeId=a.Nodes[0].Id};
            string root=OwnedSessionRoot("weave-native-chain-health-",nonce);
            try
            {
                var bundle=new MihomoConfigBuilder().Build([a,b],[],b.Id,b.Nodes[0].Id,options,root);
                VerifyOwnedProviderFiles(bundle,new(){{"provider-"+a.Id,[("entry",entry.Port)]},{"provider-"+b.Id,[("exit",exit.Port)]}});
                var rewritten=RestrictYaml(File.ReadAllText(bundle.ConfigPath),url,dnsTarget,2);
                var y=Parse(rewritten);Assert.All(Map(y,"proxy-providers").Children.Values,x=>
                    Assert.Equal("false",Scalar(Map((YamlMappingNode)x,"health-check"),"enable")));
                File.WriteAllText(bundle.ConfigPath,rewritten);
                await using (var process=new MihomoProcess(core))
                {
                    Assert.True((await process.ValidateConfigAsync(bundle,ct)).IsValid);await process.StartAsync(bundle,ct);
                    using var handler=new SocketsHttpHandler{UseProxy=false,AllowAutoRedirect=false};
                    using var client=new HttpClient(handler){BaseAddress=new Uri($"http://127.0.0.1:{bundle.ControllerPort}/"),Timeout=Timeout.InfiniteTimeSpan};
                    client.DefaultRequestHeaders.Authorization=new AuthenticationHeaderValue("Bearer",bundle.ControllerSecret);
                    // Exceed two accelerated intervals; neither provider may initialize or gain per-URL history.
                    long started=Stopwatch.GetTimestamp();int samples=0;
                    do
                    {
                        entry.RequireRunning();exit.RequireRunning();
                        using var j=await GetAsync(client,"providers/proxies",ct);
                        Assert.Null(ReadHealth(j.RootElement,"provider-"+a.Id,NodeName(a,"entry"),url));
                        Assert.Null(ReadHealth(j.RootElement,"provider-"+b.Id,NodeName(b,"exit"),url));
                        Assert.Empty(entry.Records);Assert.Empty(exit.Records);samples++;
                        await Task.Delay(200,ct);
                    }while(Stopwatch.GetElapsedTime(started)<TimeSpan.FromSeconds(Interval*2+1));
                    Assert.False(sink.Pending());Assert.Equal(0,dns.Available);
                    evidence=JsonSerializer.Serialize(new{observations=samples,milliseconds=Stopwatch.GetElapsedTime(started).TotalMilliseconds,
                        entryRequests=entry.Records.Length,exitRequests=exit.Records.Length,ownedCoreSha=CoreSha,nonce});
                }
            }
            finally{await NativeSessionCleanup.DeleteAsync(root);}
        }
        Assert.NotNull(evidence);output.WriteLine("NATIVE_CHAIN_NO_HEALTH_LOCAL "+evidence);
    }
}
