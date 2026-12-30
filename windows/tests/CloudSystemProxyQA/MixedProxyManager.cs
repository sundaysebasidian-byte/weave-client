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
using Weave.Windows.Core;
using Weave.Windows.Core.Tests;

namespace Weave.CloudProxyIdentity;

// Exact prior real public-relay primitives with only new dedicated ref/env.
// Parent is not the test user's proxy identity, and never changes its HKCU.
internal static class MixedProxyManager
{
    private const string Repository = LeaseContract.Repo;
    private const string Ref = LeaseContract.Ref;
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

    private static string HostedCore()
    {
        static string? E(string k)=>Environment.GetEnvironmentVariable(k);
        if(!OperatingSystem.IsWindows() || E("GITHUB_ACTIONS")!="true" || E("RUNNER_OS")!="Windows" ||
           E("GITHUB_REPOSITORY")!=Repository || E("GITHUB_REF")!=Ref || E("GITHUB_EVENT_NAME")!="push" ||
           E("GITHUB_RUN_ATTEMPT")!="1" || E("WEAVE_CLOUD_SYSTEM_PROXY")!="1")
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
        return new((int)reply.StatusCode,CloudPublicProxyTransitTests.ExactDns(bytes.ToArray()),watch.ElapsedMilliseconds);
    }

    private static void DeleteOwnedCore(ReceiptDirectory dir)
    {
        if(!Directory.Exists(dir.Core))return;
        ReceiptDirectory.RequireRegularDirectory(dir.Core);
        var dirs=new Queue<string>();dirs.Enqueue(dir.Core);int directories=0,files=0;
        while(dirs.TryDequeue(out var parent)){
            if(++directories>128)throw new IOException("bounded core directory roster");
            foreach(var path in Directory.EnumerateFileSystemEntries(parent)){
                var attrs=File.GetAttributes(path);
                if(attrs.HasFlag(FileAttributes.ReparsePoint))throw new IOException("unexpected core reparse point");
                if(attrs.HasFlag(FileAttributes.Directory))dirs.Enqueue(path);
                else if(++files>1024)throw new IOException("bounded core file roster");
            }
        }
        Directory.Delete(dir.Core,true);
    }
    private static async Task<bool> MixedClosed(int port,CancellationToken token)
    {
        if(port is <1 or >65535)return false;
        using var probe=new TcpClient();
        try{await probe.ConnectAsync(IPAddress.Loopback,port,token);return false;}
        catch(SocketException e)when(e.SocketErrorCode==SocketError.ConnectionRefused){return true;}
    }

    internal static async Task<int> Run(ReceiptDirectory dir,string nonce,string testSid,string exeHash)
    {
        ChildTrace.Stage("manager","core-admission");
        var core=HostedCore();
        ChildTrace.Stage("manager","fixture-listeners");
        using var deadline=new CancellationTokenSource(TimeSpan.FromSeconds(130));
        var token=deadline.Token;
        if(Directory.Exists(dir.Core)||File.Exists(dir.Core))throw new IOException("preexisting isolated core folder");
        using var dns=new UdpClient(new IPEndPoint(IPAddress.Loopback,0));
        string dnsEndpoint=$"127.0.0.1:{((IPEndPoint)dns.Client.LocalEndPoint!).Port}";
        using var relay=new TcpListener(IPAddress.Loopback,0);relay.Start();
        int port=((IPEndPoint)relay.LocalEndpoint).Port,mixed=0;
        var secret="fixture-"+Guid.NewGuid().ToString("N");var auth="Basic "+Convert.ToBase64String(Encoding.ASCII.GetBytes(FixtureUser+":"+secret));
        using var relayLifetime=CancellationTokenSource.CreateLinkedTokenSource(token);
        Task<RelayReceipt>? witness=null;ControlSnapshot? baseline=null;bool baselineDirect=false,during=false,after=false,control=false,authed=false,remote=false,traffic=false,coreCreated=false,started=false,stopped=false,closed=false,cleaned=false,workerOk=false,guardianOk=false,normal=false;
        long sent=0,received=0,upDelta=0,downDelta=0;
        string phase="control-baseline";
        try {
            ChildTrace.Stage("manager",phase);
            baseline=ReadControl();
            phase="direct-baseline";ChildTrace.Stage("manager",phase);
            var initial=await ProbeAsync(null,token);baselineDirect=initial.Http==200&&initial.PublicA.Length>0;
            if(!baselineDirect)throw new IOException("direct control baseline");
            phase="config-build";ChildTrace.Stage("manager",phase);
            using var importer=new SubscriptionImporter();
            var record=importer.ImportText("public-transit","inline://public-transit",
                $"proxies: [{{name: fixture, type: http, server: 127.0.0.1, port: {port}, username: {FixtureUser}, password: {secret}}}]");
            var bundle=new MihomoConfigBuilder().Build([record],[],record.Id,record.Nodes.Single().Id,
                new WindowsNetworkOptions{EnableTun=false,Ipv6Enabled=false,RoutingMode=RoutingMode.Global},dir.Core);
            mixed=bundle.MixedPort;RestrictFixture(bundle,dnsEndpoint);
            await using(var process=new MihomoProcess(core))
            {
                coreCreated=true;
                try {
                    phase="config-validate";ChildTrace.Stage("manager",phase);
                    if(!(await process.ValidateConfigAsync(bundle,token)).IsValid)throw new IOException("generated isolated core invalid");
                    phase="core-start";ChildTrace.Stage("manager",phase);
                    await process.StartAsync(bundle,token);started=process.IsReady;
                    if(!started)throw new IOException("actual mixed core unavailable");
                    phase="core-counters";ChildTrace.Stage("manager",phase);
                    var counters=(await process.ReadTrafficFrameAsync(token)).Totals??throw new IOException("core counters missing");
                    if(counters.Download<0||counters.Upload<0)throw new IOException("initial counters invalid");
                    witness=RelayAsync(relay,auth,relayLifetime.Token);
                    // Parent orchestration starts exact same-user guardian and worker
                    // only AFTER this actual bound mixed listener is available.
                    phase="manager-ready";ChildTrace.Stage("manager",phase);
                    dir.Write(true,"manager-ready.json",new LeaseContract.ManagerReady(nonce,mixed));
                    phase="guardian-arm";ChildTrace.Stage("manager",phase);
                    var warm=await dir.Wait<LeaseContract.Prewarm>(false,"worker-prewarm.json",TimeSpan.FromSeconds(5),token);
                    var arm=await dir.Wait<LeaseContract.Arm>(false,"guardian-arm.json",TimeSpan.FromSeconds(35),token);
                    if(!LeaseContract.ValidPrewarm(warm,nonce,testSid)||arm.Sid!=testSid||!LeaseContract.ValidArm(arm,nonce,testSid,warm.BaselineHash))throw new InvalidDataException("actual owned guardian arm");
                    phase="worker-lease";ChildTrace.Stage("manager",phase);
                    var lease=await dir.Wait<LeaseContract.WorkerLease>(false,"worker-lease.json",TimeSpan.FromSeconds(30),token);
                    if(!LeaseContract.ValidLease(lease,arm,exeHash)||lease.Pid!=warm.WorkerPid||lease.CreationTicks!=warm.WorkerTicks)throw new InvalidDataException("actual same prewarmed test account worker");
                    phase="guardian-ack";ChildTrace.Stage("manager",phase);
                    var ack=await dir.Wait<LeaseContract.Ack>(false,"guardian-ack.json",TimeSpan.FromSeconds(12),token);
                    if(!LeaseContract.ValidAck(ack,lease))throw new InvalidDataException("actual independent guardian ack");
                    phase="worker-enabled";ChildTrace.Stage("manager",phase);
                    var enabled=await dir.Wait<LeaseContract.Enabled>(false,"worker-enabled.json",TimeSpan.FromSeconds(32),token);
                    if(!LeaseContract.ValidEnabled(enabled,lease))throw new InvalidDataException("actual same-user proxy and backup");
                    phase="control-during";ChildTrace.Stage("manager",phase);
                    var current=await ProbeAsync(null,token);during=current.Http==200&&current.PublicA.Length>0;
                    control=ReadControl()==baseline;
                    if(!during||!control)throw new IOException("actual independent management path changed");
                    dir.Write(true,"manager-permit.json",new LeaseContract.Permit(nonce,lease.Pid,lease.CreationTicks,true,true));
                    phase="relay-transit";ChildTrace.Stage("manager",phase);
                    var transit=await witness.WaitAsync(token);
                    authed=transit.Authenticated;remote=transit.Remote==PublicIP;sent=transit.Sent;received=transit.Received;
                    if(!authed||!remote||sent<=0||received<=0)throw new IOException("actual fixed relay transit");
                    phase="worker-final";ChildTrace.Stage("manager",phase);
                    var final=await dir.Wait<LeaseContract.WorkerFinal>(false,"worker-final.json",TimeSpan.FromSeconds(35),token);
                    workerOk=LeaseContract.WorkerGood(final,lease);
                    phase="guardian-final";ChildTrace.Stage("manager",phase);
                    var guardian=await dir.Wait<LeaseContract.GuardianFinal>(false,"guardian-final.json",TimeSpan.FromSeconds(30),token);
                    guardianOk=LeaseContract.GuardianGood(guardian,nonce);
                    if(!workerOk||!guardianOk)throw new IOException("actual normal independent worker/guardian cleanup required");
                    phase="relay-counters";ChildTrace.Stage("manager",phase);
                    for(int i=0;i<8;i++){
                        var total=(await process.ReadTrafficFrameAsync(token)).Totals??throw new IOException("core counters missing");
                        if(total.Download<counters.Download||total.Upload<counters.Upload)throw new IOException("core counter reset");
                        downDelta=total.Download-counters.Download;upDelta=total.Upload-counters.Upload;
                        // This exact equality was observed by the prior public
                        // mixed-proxy canary. Any unrelated bytes fail admission.
                        if(downDelta==received&&upDelta==sent){traffic=true;break;}
                        if(downDelta>received||upDelta>sent)break;
                        await Task.Delay(200,token);
                    }
                    if(!traffic)throw new IOException("actual relay and core byte mismatch");
                    phase="core-stop";ChildTrace.Stage("manager",phase);
                    await process.StopAsync(token);stopped=!process.IsReady&&!process.IsRunning;
                    if(!stopped)throw new IOException("owned core still running");
                }
                finally {
                    if(!stopped){
                        using var clean=new CancellationTokenSource(TimeSpan.FromSeconds(10));
                        try{await process.StopAsync(clean.Token);stopped=!process.IsReady&&!process.IsRunning;}catch{stopped=false;}
                    }
                }
            }
            phase="core-closed";ChildTrace.Stage("manager",phase);
            closed=await MixedClosed(mixed,token);
            if(!closed)throw new IOException("owned mixed listener retained");
            phase="control-after";ChildTrace.Stage("manager",phase);
            var tail=await ProbeAsync(null,token);after=tail.Http==200&&tail.PublicA.Length>0;
            control=control&&ReadControl()==baseline;
            if(!after||!control)throw new IOException("management path restore mismatch");
            phase="core-cleanup";ChildTrace.Stage("manager",phase);
            DeleteOwnedCore(dir);cleaned=!Directory.Exists(dir.Core);
            normal=cleaned;
        }catch(Exception e){ChildTrace.Red("manager",phase,e);}
        finally {
            relayLifetime.Cancel();relay.Stop();
            if(witness is not null){try{await witness.WaitAsync(TimeSpan.FromSeconds(3));}catch{}}
            if(!closed&&mixed>0&&(!coreCreated||stopped)){
                using var check=new CancellationTokenSource(TimeSpan.FromSeconds(4));
                try{closed=await MixedClosed(mixed,check.Token);}catch{closed=false;}
            }
            if(Directory.Exists(dir.Core)&&(!coreCreated||stopped)&& (mixed==0||closed))
                try{DeleteOwnedCore(dir);}catch{}
            cleaned=!Directory.Exists(dir.Core);
            bool cleanupProven=cleaned&&(!coreCreated||stopped)&&(mixed==0||closed);
            normal=normal&&cleanupProven;
            var receipt=new LeaseContract.ManagerFinal(nonce,baselineDirect,during,after,control,authed,remote,traffic,stopped,closed,cleaned,workerOk,guardianOk,coreCreated,mixed>0,cleanupProven,normal,sent,received,upDelta,downDelta);
            try{dir.Write(true,"manager-final.json",receipt);}catch(Exception e){ChildTrace.Red("manager","manager-final",e);normal=false;}
            Console.WriteLine("SYSTEM_PROXY_MANAGER "+JsonSerializer.Serialize(new{baselineDirect,during,after,control,authed,remote,traffic,stopped,closed,cleaned,workerOk,guardianOk,coreCreated,mixedAllocated=mixed>0,cleanupProven,normal,sent,received,upDelta,downDelta}));
        }
        return normal&&cleaned?0:21;
    }
}
internal static class CloudPublicHeaderExtensions
{
 internal static bool AnyNonAscii(this ReadOnlySpan<byte> bytes){foreach(byte b in bytes)if(b>127)return true;return false;}
}
