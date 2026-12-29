using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using Microsoft.Win32;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using YamlDotNet.RepresentationModel;
using Xunit.Abstractions;

namespace Weave.Windows.Core.Tests;

// Test-only, dedicated free Windows runner. No registry, system proxy, route,
// TUN, DNS configuration or account changes. Exactly one public neutral TLS
// destination; only the real shipping mixed proxy and authenticated fixture
// CONNECT relay can carry the measured proxied request.
[Collection("Native data path")]
public sealed class CloudPublicProxyTransitTests(ITestOutputHelper output)
{
    private const string Repository = "sundaysebasidian-byte/weave-client";
    private const string Ref = "refs/heads/windows/qa-cloud-public-proxy-1229-56eb9aa-v1";
    private const string CoreSHA = "cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6";
    private const string PublicIP = "1.1.1.1";
    private const string Authority = PublicIP + ":443";
    private static readonly Uri PublicDoH = new("https://1.1.1.1/dns-query?name=example.com&type=A");
    private const int MaxHeader = 8192, MaxTunnel = 1024 * 1024, MaxAnswer = 64 * 1024;
    private const string FixtureUser = "weave-public-fixture";

    internal static bool ExactConnect(ReadOnlySpan<byte> bytes, string auth)
    {
        if (bytes.Length < 10 || bytes.Length > MaxHeader ||
            !bytes.EndsWith("\r\n\r\n"u8) || bytes.AnyNonAscii()) return false;
        var text = Encoding.ASCII.GetString(bytes);
        var rows = text[..^4].Split("\r\n", StringSplitOptions.None);
        if (rows.Length < 2 || (rows[0] != "CONNECT " + Authority + " HTTP/1.1" && rows[0] != "CONNECT " + Authority + " HTTP/1.0")) return false;
        var headers = new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
        foreach (var line in rows.Skip(1))
        {
            var colon = line.IndexOf(':');
            if (colon <= 0 || line[..colon].Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-') ||
                line[(colon+1)..].Any(c => c < 32 && c != '\t' || c == 127) ||
                !headers.TryAdd(line[..colon],line[(colon+1)..].Trim())) return false;
        }
        if (headers.TryGetValue("Host",out var host) && host != Authority) return false;
        if (headers.ContainsKey("Transfer-Encoding") || headers.ContainsKey("Content-Length")) return false;
        return headers.TryGetValue("Proxy-Authorization",out var actual) &&
            CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(actual),Encoding.ASCII.GetBytes(auth));
    }

    internal static bool PublicV4(string? value)
    {
        if (!IPAddress.TryParse(value, out var ip) || ip.AddressFamily != AddressFamily.InterNetwork || ip.ToString()!=value) return false;
        var a=ip.GetAddressBytes();
        return a[0] is >0 and <224 and not 10 and not 127 &&
            !(a[0]==100 && a[1] is >=64 and <=127) && !(a[0]==169 && a[1]==254) &&
            !(a[0]==172 && a[1] is >=16 and <=31) &&
            !(a[0]==192 && (a[1]==168 || a[1]==0 && a[2] is 0 or 2 || a[1]==88 && a[2]==99)) &&
            !(a[0]==198 && (a[1] is 18 or 19 || a[1]==51 && a[2]==100)) &&
            !(a[0]==203 && a[1]==0 && a[2]==113);
    }

    internal static string[] ExactDns(ReadOnlyMemory<byte> bytes)
    {
        if (bytes.Length is <=0 or >MaxAnswer) throw new InvalidDataException("Invalid neutral answer length.");
        using var json=JsonDocument.Parse(bytes);
        var root=json.RootElement;
        if(root.ValueKind!=JsonValueKind.Object || root.EnumerateObject().Select(x=>x.Name).Distinct(StringComparer.Ordinal).Count()!=root.EnumerateObject().Count() ||
           !root.TryGetProperty("Status",out var status) || status.ValueKind!=JsonValueKind.Number || !status.TryGetInt32(out int code) || code!=0 ||
           !root.TryGetProperty("Question",out var questions) || questions.ValueKind!=JsonValueKind.Array || questions.GetArrayLength()!=1 ||
           !ExactRow(questions[0],answer:false,out _) ||
           !root.TryGetProperty("Answer",out var answers) || answers.ValueKind!=JsonValueKind.Array || answers.GetArrayLength() is <=0 or >32)
          throw new InvalidDataException("Neutral DNS response not verified.");
        var ips=new List<string>();
        foreach(var r in answers.EnumerateArray())
        {
            if(!ExactRow(r,answer:true,out var ip) || !PublicV4(ip)) throw new InvalidDataException("Unexpected neutral answer.");
            ips.Add(ip!);
        }
        if(ips.Distinct(StringComparer.Ordinal).Count()!=ips.Count) throw new InvalidDataException("Duplicate answer.");
        return ips.Order(StringComparer.Ordinal).ToArray();
    }
    private static bool ExactRow(JsonElement row,bool answer,out string? ip)
    {
        ip=null;
        if(row.ValueKind!=JsonValueKind.Object || row.EnumerateObject().Select(x=>x.Name).Distinct(StringComparer.Ordinal).Count()!=row.EnumerateObject().Count() ||
           !row.TryGetProperty("name",out var name) || name.ValueKind!=JsonValueKind.String ||
           name.GetString() is not ("example.com" or "example.com.") ||
           !row.TryGetProperty("type",out var t) || t.ValueKind!=JsonValueKind.Number || !t.TryGetInt32(out int ty) || ty!=1) return false;
        if(!answer)return true;
        if(!row.TryGetProperty("data",out var d)||d.ValueKind!=JsonValueKind.String)return false;
        ip=d.GetString();return true;
    }

    [Fact]
    public void ExactPublicRelayAndDnsContractRejectsUnrelatedTraffic()
    {
        const string auth="Basic abc";
        byte[] Request(string first="CONNECT 1.1.1.1:443 HTTP/1.1",string extra="Host: 1.1.1.1:443\r\n",string authorization=auth)=>
            Encoding.ASCII.GetBytes(first+"\r\n"+extra+"Proxy-Authorization: "+authorization+"\r\n\r\n");
        Assert.True(ExactConnect(Request(),auth));Assert.True(ExactConnect(Request("CONNECT 1.1.1.1:443 HTTP/1.0",""),auth));
        foreach(var value in new[]{Request("CONNECT 127.0.0.1:443 HTTP/1.1"),Request("CONNECT 1.1.1.1:80 HTTP/1.1"),
            Request("CONNECT example.com:443 HTTP/1.1"),Request("GET https://1.1.1.1/ HTTP/1.1"),
            Request(extra:"Host: example.com:443\r\n"),Request(extra:"Host: 1.1.1.1:443\r\nHost: 1.1.1.1:443\r\n"),
            Request(extra:"Content-Length: 1\r\n"),Request(extra:"Proxy-Authorization: Basic abc\r\n"),
            Request(authorization:"Basic wrong"), Request()[..^2], Request().Concat("extra"u8.ToArray()).ToArray(),
            new byte[MaxHeader+1]}) Assert.False(ExactConnect(value,auth));
        byte[] Dns(string name="example.com",string ip="104.20.23.154",int status=0,int type=1)=>Encoding.UTF8.GetBytes(
            $$"""{"Status":{{status}},"Question":[{"name":"{{name}}","type":1}],"Answer":[{"name":"{{name}}","type":{{type}},"data":"{{ip}}"}]}""");
        Assert.Equal(new[]{"104.20.23.154"},ExactDns(Dns()));
        Assert.Equal(new[]{"172.66.147.243"},ExactDns(Dns("example.com.","172.66.147.243")));
        foreach(var raw in new[]{Dns("notexample.com"),Dns("example.com.."),Dns(type:28),Dns(status:3),Dns(ip:"127.0.0.1"),
            Dns(ip:"10.0.0.1"),Dns(ip:"198.51.100.1"),Dns(ip:"100.64.0.1"),Dns(ip:"::ffff:1.1.1.1"),
            Encoding.UTF8.GetBytes("{}"),Encoding.UTF8.GetBytes("{\"Status\":0,\"Status\":0}")}) Assert.ThrowsAny<InvalidDataException>(()=>ExactDns(raw));
    }

    private static string HostedCore()
    {
        static string? E(string k)=>Environment.GetEnvironmentVariable(k);
        if(!OperatingSystem.IsWindows() || E("GITHUB_ACTIONS")!="true" || E("RUNNER_OS")!="Windows" ||
           E("GITHUB_REPOSITORY")!=Repository || E("GITHUB_REF")!=Ref || E("GITHUB_EVENT_NAME")!="push" ||
           E("GITHUB_RUN_ATTEMPT")!="1" || E("WEAVE_CLOUD_PUBLIC_TRANSIT")!="1")
            throw new InvalidOperationException("Dedicated hosted public transit fixture only.");
        string workspace=Path.GetFullPath(E("GITHUB_WORKSPACE")??throw new InvalidOperationException());
        var core=Path.Combine(workspace,"windows","src","Weave.Windows","runtime","mihomo.exe");
        if (!string.Equals(Path.GetFullPath(E("WEAVE_TEST_CORE")??""),core,StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("Unexpected bundled core path.");
        for(DirectoryInfo? d=new(Path.GetDirectoryName(core)!);d is not null;d=d.Parent)
            if(!d.Exists || d.Attributes.HasFlag(FileAttributes.ReparsePoint))throw new InvalidDataException("Invalid core ancestry.");
        var file=new FileInfo(core);
        if(!file.Exists||file.Attributes.HasFlag(FileAttributes.ReparsePoint)||file.Length!=50132992)throw new InvalidDataException("Core file mismatch.");
        using var stream=file.OpenRead();
        if(Convert.ToHexString(SHA256.HashData(stream)).ToLowerInvariant()!=CoreSHA)throw new InvalidDataException("Core digest mismatch.");
        return core;
    }

    private static void RestrictFixture(RuntimeBundle bundle,string dnsEndpoint)
    {
        var yaml=new YamlStream();using(var f=File.OpenText(bundle.ConfigPath))yaml.Load(f);
        var root=(YamlMappingNode)yaml.Documents.Single().RootNode;
        string Scalar(YamlMappingNode n,string key)=>((YamlScalarNode)n.Children[new YamlScalarNode(key)]).Value!;
        if(bundle.RequiresTun||root.Children.ContainsKey(new YamlScalarNode("tun"))||
            Scalar(root,"bind-address")!="127.0.0.1"||Scalar(root,"allow-lan")!="false"||Scalar(root,"mode")!="rule"||
            Scalar(root,"geo-auto-update")!="false"||Scalar(root,"ipv6")!="false")
            throw new InvalidDataException("Unexpected generated non-TUN proxy configuration.");
        var dns=(YamlMappingNode)root.Children[new YamlScalarNode("dns")];
        foreach(var f in new[]{"default-nameserver","nameserver","proxy-server-nameserver"})
            dns.Children[new YamlScalarNode(f)]=new YamlSequenceNode(new YamlScalarNode(dnsEndpoint));
        var health="http://weave-cloud-proxy-fixture.invalid/health";
        int count=0;
        void ReplaceUrls(YamlNode node)
        {
            if(node is YamlMappingNode map)
                foreach(var k in map.Children.Keys.ToArray())
                    if(k is YamlScalarNode{Value:"url"}){map.Children[k]=new YamlScalarNode(health);count++;}else ReplaceUrls(map.Children[k]);
            else if(node is YamlSequenceNode seq)foreach(var child in seq.Children)ReplaceUrls(child);
        }
        ReplaceUrls(root);
        if(count!=2)throw new InvalidDataException("Unexpected generated health endpoints.");
        root.Children[new YamlScalarNode("rules")]=new YamlSequenceNode(
            new YamlScalarNode("IP-CIDR,1.1.1.1/32,DEFAULT,no-resolve"),
            new YamlScalarNode("MATCH,REJECT"));
        using(var writer=File.CreateText(bundle.ConfigPath))yaml.Save(writer,assignAnchors:false);
        var text=File.ReadAllText(bundle.ConfigPath);
        var urls=System.Text.RegularExpressions.Regex.Matches(text,@"https?://[^\s'""\]\},]+").Select(m=>m.Value).ToArray();
        if(urls.Length!=2||urls.Any(u=>u!=health))throw new InvalidDataException("Unexpected generated URL after isolation.");
    }

    private sealed record RelayReceipt(bool Authenticated,string Remote,int Sent,int Received);
    private static async Task<RelayReceipt> RelayAsync(TcpListener listener,string auth,CancellationToken token)
    {
        using var from=await listener.AcceptTcpClientAsync(token);
        if(from.Client.RemoteEndPoint is not IPEndPoint peer||!IPAddress.IsLoopback(peer.Address))throw new IOException("Foreign relay peer.");
        using var incoming=from.GetStream();
        using var header=new MemoryStream();
        var one=new byte[1];
        while(header.Length<MaxHeader)
        {
            if(await incoming.ReadAsync(one,token)!=1)throw new IOException("Relay header ended.");
            header.WriteByte(one[0]);
            if(header.Length>=4 && header.GetBuffer().AsSpan((int)header.Length-4,4).SequenceEqual("\r\n\r\n"u8))break;
        }
        if(!ExactConnect(header.GetBuffer().AsSpan(0,(int)header.Length),auth))throw new IOException("Relay request denied.");
        using var target=new TcpClient(AddressFamily.InterNetwork);
        await target.ConnectAsync(IPAddress.Parse(PublicIP),443,token);
        if(target.Client.RemoteEndPoint is not IPEndPoint exact||exact.Address.ToString()!=PublicIP||exact.Port!=443)
            throw new IOException("Relay unexpected destination.");
        using var outgoing=target.GetStream();
        await incoming.WriteAsync("HTTP/1.1 200 Connection Established\r\n\r\n"u8.ToArray(),token);
        static async Task<int> Pump(NetworkStream source,NetworkStream destination,Socket destinationSocket,CancellationToken token)
        {
            byte[] buffer=new byte[8192];int total=0;
            while(true){
                var n=await source.ReadAsync(buffer,token);if(n==0)break;
                total=checked(total+n);if(total>MaxTunnel)throw new IOException("Relay byte cap exceeded.");
                await destination.WriteAsync(buffer.AsMemory(0,n),token);
            }
            try{destinationSocket.Shutdown(SocketShutdown.Send);}catch(SocketException){}
            return total;
        }
        var sent=Pump(incoming,outgoing,target.Client,token);var received=Pump(outgoing,incoming,from.Client,token);
        await Task.WhenAll(sent,received);
        return new(true,exact.Address.ToString(),await sent,await received);
    }

    // Read-only control snapshot from the disposable hosted identity. Never
    // publish adapter addresses, DNS names, raw registry values, or other state.
    [DllImport("iphlpapi.dll",ExactSpelling=true)]
    private static extern uint GetBestInterfaceEx(IntPtr address,out uint index);
    private sealed record ControlSnapshot(uint Interface,string GatewayDns,string UserProxy);
    [System.Runtime.Versioning.SupportedOSPlatform("windows")]
    private static ControlSnapshot ReadControl()
    {
        if(!OperatingSystem.IsWindows())throw new PlatformNotSupportedException();
        byte[] sockaddr=new byte[128];
        System.Buffers.Binary.BinaryPrimitives.WriteUInt16LittleEndian(sockaddr,2);
        IPAddress.Parse(PublicIP).GetAddressBytes().CopyTo(sockaddr,4);
        var pinned=GCHandle.Alloc(sockaddr,GCHandleType.Pinned);
        uint index;
        try{if(GetBestInterfaceEx(pinned.AddrOfPinnedObject(),out index)!=0||index==0)throw new IOException("Direct route unavailable.");}
        finally{pinned.Free();}
        var rows=NetworkInterface.GetAllNetworkInterfaces().OrderBy(n=>n.Id,StringComparer.Ordinal).Select(n=>{
            var ip=n.GetIPProperties();
            return new{n.Id,status=n.OperationalStatus.ToString(),
                gateway=ip.GatewayAddresses.Select(a=>a.Address.ToString()).Order(StringComparer.Ordinal).ToArray(),
                dns=ip.DnsAddresses.Select(a=>a.ToString()).Order(StringComparer.Ordinal).ToArray()};
        }).ToArray();
        if(rows.Length==0)throw new IOException("No network interfaces.");
        using var key=Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Internet Settings",writable:false);
        var proxy=new[]{"ProxyEnable","ProxyServer","ProxyOverride","AutoConfigURL"}
            .Select(name=>new{name,kind=key?.GetValueNames().Contains(name,StringComparer.OrdinalIgnoreCase)==true?key!.GetValueKind(name).ToString():null,
                value=key?.GetValue(name,null,RegistryValueOptions.DoNotExpandEnvironmentNames)}).ToArray();
        return new(index,JsonSerializer.Serialize(rows),JsonSerializer.Serialize(proxy));
    }

    private sealed record DnsReceipt(int Http,string[] PublicA,long ElapsedMs);
    private static async Task<DnsReceipt> ProbeAsync(int? mixedPort,CancellationToken token)
    {
        using var handler=new SocketsHttpHandler{UseProxy=mixedPort is not null,AllowAutoRedirect=false,UseCookies=false,ConnectTimeout=TimeSpan.FromSeconds(10)};
        if(mixedPort is { } p)handler.Proxy=new WebProxy(new Uri($"http://127.0.0.1:{p}"));
        using var http=new HttpClient(handler);
        using var request=new HttpRequestMessage(HttpMethod.Get,PublicDoH);
        request.Headers.Accept.ParseAdd("application/dns-json");request.Headers.ConnectionClose=true;
        var watch=System.Diagnostics.Stopwatch.StartNew();
        using var reply=await http.SendAsync(request,HttpCompletionOption.ResponseHeadersRead,token);
        if(reply.StatusCode!=HttpStatusCode.OK||reply.RequestMessage?.RequestUri!=PublicDoH||
           reply.Content.Headers.ContentType?.MediaType!="application/dns-json")throw new IOException("Neutral HTTPS/DoH response rejected.");
        using var stream=await reply.Content.ReadAsStreamAsync(token);using var bytes=new MemoryStream();
        var buffer=new byte[4096];while(true){var count=await stream.ReadAsync(buffer,token);if(count==0)break;
            if(bytes.Length+count>MaxAnswer)throw new IOException("Neutral response cap.");bytes.Write(buffer,0,count);}
        return new((int)reply.StatusCode,ExactDns(bytes.ToArray()),watch.ElapsedMilliseconds);
    }

    [Fact]
    public async Task ActualShippingMixedProxyCarriesPublicTlsDoHAndStopsWithoutChangingControl()
    {
        var core=HostedCore();
        if(!OperatingSystem.IsWindows())throw new PlatformNotSupportedException();
        using var deadline=new CancellationTokenSource(TimeSpan.FromSeconds(70));
        var token=deadline.Token;
        var runRoot=Path.GetFullPath(Environment.GetEnvironmentVariable("RUNNER_TEMP")??throw new InvalidOperationException());
        for(DirectoryInfo? d=new(runRoot);d is not null;d=d.Parent)
            if(!d.Exists||d.Attributes.HasFlag(FileAttributes.ReparsePoint))throw new InvalidDataException("Invalid isolated runner temp.");
        var nonce=Guid.NewGuid().ToString("N");
        string folder=Path.Combine(runRoot,"weave-cloud-proxy-public-"+nonce);
        if(File.Exists(folder)||Directory.Exists(folder))throw new IOException("Preexisting fixture directory.");
        using var dns=new UdpClient(new IPEndPoint(IPAddress.Loopback,0));
        string dnsEndpoint=$"127.0.0.1:{((IPEndPoint)dns.Client.LocalEndPoint!).Port}";
        using var relay=new TcpListener(IPAddress.Loopback,0);relay.Start();
        int port=((IPEndPoint)relay.LocalEndpoint).Port, mixed=0;
        var secret="fixture-"+nonce;var auth="Basic "+Convert.ToBase64String(Encoding.ASCII.GetBytes(FixtureUser+":"+secret));
        using var relayLifetime=CancellationTokenSource.CreateLinkedTokenSource(token);
        Task<RelayReceipt>? witness=null;
        bool coreCreated=false, started=false, stopped=false, cleaned=false;
        try
        {
            var baselineControl=ReadControl();
            var directBefore=await ProbeAsync(null,token);
            using var importer=new SubscriptionImporter();
            var record=importer.ImportText("public-transit","inline://public-transit",
                $"proxies: [{{name: fixture, type: http, server: 127.0.0.1, port: {port}, username: {FixtureUser}, password: {secret}}}]");
            var bundle=new MihomoConfigBuilder().Build([record],[],record.Id,record.Nodes.Single().Id,
                new WindowsNetworkOptions{EnableTun=false,Ipv6Enabled=false,RoutingMode=RoutingMode.Global},folder);
            mixed=bundle.MixedPort;RestrictFixture(bundle,dnsEndpoint);
            DnsReceipt proxied,directDuring;RelayReceipt transit;long beforeDown,beforeUp,afterDown=0,afterUp=0;
            await using(var process=new MihomoProcess(core))
            {
                coreCreated=true;
                try
                {
                if(!(await process.ValidateConfigAsync(bundle,token)).IsValid)throw new IOException("Generated fixture configuration invalid.");
                await process.StartAsync(bundle,token);started=process.IsReady;
                if(!started)throw new IOException("Product proxy not ready.");
                var baseline=(await process.ReadTrafficFrameAsync(token)).Totals??throw new IOException("Product traffic totals absent.");
                beforeDown=baseline.Download;beforeUp=baseline.Upload;
                if(beforeDown<0||beforeUp<0)throw new IOException("Invalid initial traffic.");
                witness=RelayAsync(relay,auth,relayLifetime.Token);
                proxied=await ProbeAsync(mixed,token);
                transit=await witness;
                if(!transit.Authenticated||transit.Remote!=PublicIP||transit.Sent<=0||transit.Received<=0)throw new IOException("Missing real relay transit.");
                directDuring=await ProbeAsync(null,token);
                if(ReadControl()!=baselineControl)throw new IOException("Control route, DNS/gateway or user proxy changed.");
                for(int i=0;i<5;i++)
                {
                    var totals=(await process.ReadTrafficFrameAsync(token)).Totals??throw new IOException("Product traffic totals absent.");
                    afterDown=totals.Download;afterUp=totals.Upload;
                    if(afterDown>beforeDown&&afterUp>beforeUp)break;
                    await Task.Delay(200,token);
                }
                if(afterDown<=beforeDown||afterUp<=beforeUp)throw new IOException("No product traffic counter increase.");
                await process.StopAsync(token);stopped=!process.IsReady&&!process.IsRunning;
                if(!stopped)throw new IOException("Product core did not stop.");
                }
                finally
                {
                    if(!stopped)
                    {
                        // Local bounded cleanup remains independent of the
                        // request deadline. Never remove uncertain active files.
                        using var cleanupDeadline=new CancellationTokenSource(TimeSpan.FromSeconds(10));
                        try{await process.StopAsync(cleanupDeadline.Token);stopped=!process.IsReady&&!process.IsRunning;}
                        catch(Exception){stopped=false;}
                    }
                }
            }
            // Direct independent HTTP control remains functional during and after
            // product proxy use. The mixed endpoint must be actually closed.
            using(var probe=new TcpClient()){
                try{await probe.ConnectAsync(IPAddress.Loopback,mixed,token);throw new IOException("Owned mixed endpoint retained.");}
                catch(SocketException e)when(e.SocketErrorCode==SocketError.ConnectionRefused){}
            }
            var directAfter=await ProbeAsync(null,token);
            if(ReadControl()!=baselineControl)throw new IOException("Control route, DNS/gateway or user proxy remained changed.");
            Directory.Delete(folder,true);cleaned=!Directory.Exists(folder);
            if(!cleaned)throw new IOException("Fixture directory retained.");
            output.WriteLine("CLOUD_PUBLIC_PROXY_ACTUAL "+JsonSerializer.Serialize(new{scope="actual product mixed proxy + public IPv4 TLS/DoH only",coreSha=CoreSHA,
                directBefore,directDuring,proxied,directAfter,transit,beforeDown,beforeUp,afterDown,afterUp,
                mixedEndpointClosed=true,controlRouteDnsAndProxyUnchanged=true,started,stopped,cleaned,tun=false,systemProxy=false,systemDns=false,independentGuest=false,ipv6=false}));
        }
        finally
        {
            relayLifetime.Cancel();relay.Stop();
            if(witness is not null)try{await witness;}catch(Exception){}
            // Cleanup result is independent from the success assertion.
            if(Directory.Exists(folder)&&(!coreCreated||stopped))try{Directory.Delete(folder,true);}catch(IOException){}
            output.WriteLine("CLOUD_PUBLIC_PROXY_CLEANUP "+JsonSerializer.Serialize(new{started,stopped,folderAbsent=!Directory.Exists(folder),relayStopped=true}));
        }
    }
}
internal static class CloudPublicHeaderExtensions
{
 internal static bool AnyNonAscii(this ReadOnlySpan<byte> bytes){foreach(byte b in bytes)if(b>127)return true;return false;}
}
