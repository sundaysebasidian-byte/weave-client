using System.Net;
using System.Diagnostics;
using System.Globalization;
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

// Test-only dedicated disposable Windows host. Exact shipping config builder,
// pinned core binary and controller traffic client, but test-only auto-route
// and strict-route disabled to avoid management DNS/WFP/default route changes.
// The independent guardian admits one exact owned TUN IPv4 /32. No production
// full strict VPN, external guest management, or IPv6 transit claim.
[Collection("Native data path")]
public sealed class CloudPublicTunTransitTests(ITestOutputHelper output)
{
    private const string Repository = "sundaysebasidian-byte/weave-client";
    private const string Ref = "refs/heads/windows/qa-cloud-tun-scoped-1229-e80a363-v1-3";
    private const string CoreSHA = "cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6";
    private const string PublicIP = "1.1.1.1";
    private const string Authority = PublicIP + ":443";
    private static readonly Uri PublicDoH = new("https://1.1.1.1/dns-query?name=example.com&type=A");
    private static readonly Uri ControlDoH = new("https://1.0.0.1/dns-query?name=example.com&type=A");
    private const string ControlIP = "1.0.0.1";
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

    private sealed record HostPlan(string Root,string Nonce,string Core,string Session,string Sha,string Pwsh,int GuardianPid,DateTimeOffset GuardianBirth,DateTimeOffset Deadline);

    private static string E(string key)=>Environment.GetEnvironmentVariable(key)??throw new InvalidOperationException("Hosted fixture identity absent.");
    private static void NoReparse(string path)
    {
        for(DirectoryInfo? d=new(path);d is not null;d=d.Parent)
            if(!d.Exists || d.Attributes.HasFlag(FileAttributes.ReparsePoint))throw new InvalidDataException("Invalid owned ancestry.");
    }
    private static JsonDocument ReadOwnedJson(string path,string? expectedHash=null)
    {
        NoReparse(Path.GetDirectoryName(path)!);
        var f=new FileInfo(path);
        if(!f.Exists||f.Attributes.HasFlag(FileAttributes.ReparsePoint)||f.Length is <=0 or >65536)throw new InvalidDataException("Owned JSON absent or invalid.");
        var raw=File.ReadAllBytes(path);
        if(raw.Length!=f.Length||expectedHash is not null&&Convert.ToHexString(SHA256.HashData(raw)).ToLowerInvariant()!=expectedHash)
            throw new InvalidDataException("Exact owned receipt bytes changed.");
        return JsonDocument.Parse(raw,new JsonDocumentOptions{AllowDuplicateProperties=false});
    }
    private static DateTimeOffset Date(JsonElement n,string key)=>DateTimeOffset.Parse(n.GetProperty(key).GetString()!,CultureInfo.InvariantCulture,DateTimeStyles.RoundtripKind);
    private static string Sha(string path){using var f=File.OpenRead(path);return Convert.ToHexString(SHA256.HashData(f)).ToLowerInvariant();}
    private static bool ExactPath(string a,string b)=>Path.GetFullPath(a).Equals(Path.GetFullPath(b),StringComparison.OrdinalIgnoreCase);
    private static void RequireProcess(int pid,string path,DateTimeOffset birth)
    {
        using var p=Process.GetProcessById(pid);
        if(p.HasExited||p.MainModule?.FileName is not { } actual||!ExactPath(path,actual)||
           Math.Abs((p.StartTime.ToUniversalTime()-birth.UtcDateTime).TotalMilliseconds)>1)
            throw new IOException("Owned independent process disappeared or changed.");
    }

    private static HostPlan HostedCore()
    {
        if(!OperatingSystem.IsWindows() || E("GITHUB_ACTIONS")!="true" || E("RUNNER_OS")!="Windows" ||
           E("GITHUB_REPOSITORY")!=Repository || E("GITHUB_REF")!=Ref || E("GITHUB_EVENT_NAME")!="push" ||
           E("GITHUB_RUN_ATTEMPT")!="1" || E("WEAVE_CLOUD_PUBLIC_TUN")!="1")
            throw new InvalidOperationException("Dedicated hosted public TUN fixture only.");
        var root=Path.GetFullPath(E("WEAVE_CLOUD_TUN_ROOT"));var temp=Path.GetFullPath(E("RUNNER_TEMP"));
        if(!ExactPath(Path.GetDirectoryName(root)!,temp))throw new InvalidDataException("Owned test root not direct runner temp child.");
        string prefix="weave-cloud-tun-";string leaf=Path.GetFileName(root);
        if(!leaf.StartsWith(prefix,StringComparison.Ordinal)||!Guid.TryParseExact(leaf[prefix.Length..],"N",out _))throw new InvalidDataException("Owned nonce absent.");
        string nonce=leaf[prefix.Length..];NoReparse(root);
        string core=Path.Combine(root,"weave-cloud-tun-"+nonce+".exe"),session=Path.Combine(root,"session");
        string planPath=Path.Combine(root,"plan.json");string hash=E("WEAVE_CLOUD_TUN_PLAN_SHA");
        if(hash.Length!=64||hash.Any(c=>!char.IsAsciiHexDigitLower(c))||!ExactPath(E("WEAVE_TEST_CORE"),core))throw new InvalidDataException("Exact plan/core identity mismatch.");
        using var plan=ReadOwnedJson(planPath,hash);var p=plan.RootElement;
        if(p.GetProperty("nonce").GetString()!=nonce||p.GetProperty("head").GetString()!=E("GITHUB_SHA")||
           p.GetProperty("ref").GetString()!=Ref||!ExactPath(p.GetProperty("root").GetString()!,root)||
           !ExactPath(p.GetProperty("core").GetString()!,core)||!ExactPath(p.GetProperty("session").GetString()!,session))
            throw new InvalidDataException("Exact plan contract mismatch.");
        var file=new FileInfo(core);if(!file.Exists||file.Attributes.HasFlag(FileAttributes.ReparsePoint)||file.Length!=50132992||Sha(core)!=CoreSHA)
            throw new InvalidDataException("Core bytes changed.");
        using var armed=ReadOwnedJson(Path.Combine(root,"armed.json"));var a=armed.RootElement;
        var pwsh=p.GetProperty("pwsh").GetString()!;
        if(a.GetProperty("nonce").GetString()!=nonce||a.GetProperty("planSha").GetString()!=hash||
           !a.GetProperty("sameUser").GetBoolean())throw new IOException("Independent guardian not armed.");
        var info=new HostPlan(root,nonce,core,session,hash,pwsh,a.GetProperty("guardianPid").GetInt32(),Date(a,"guardianBirthUtc"),Date(a,"deadlineUtc"));
        RequireGuardian(info,45);
        // The independent guardian can always identify and retire the test
        // mutator before any core can start, including a very fast testhost.
        var mutatorPath=Path.Combine(root,"mutator.json");
        var wait=Stopwatch.StartNew();
        while(!File.Exists(mutatorPath)&&wait.ElapsedMilliseconds<1000){Thread.Sleep(20);RequireGuardian(info,45);}
        using var mutator=ReadOwnedJson(mutatorPath);var u=mutator.RootElement;
        if(u.GetProperty("nonce").GetString()!=nonce||u.GetProperty("planSha").GetString()!=hash||
           !ExactPath(u.GetProperty("path").GetString()!,p.GetProperty("dotnet").GetString()!))
            throw new IOException("Exact mutator lease not armed.");
        RequireProcess(u.GetProperty("pid").GetInt32(),p.GetProperty("dotnet").GetString()!,Date(u,"birthUtc"));
        RequireGuardian(info,45);return info;
    }
    private static void RequireGuardian(HostPlan p,int reserve)
    {
        if(p.GuardianPid==Environment.ProcessId||DateTimeOffset.UtcNow.AddSeconds(reserve)>=p.Deadline||File.Exists(Path.Combine(p.Root,"retired.json")))
            throw new IOException("Independent guardian deadline too close or retired.");
        RequireProcess(p.GuardianPid,p.Pwsh,p.GuardianBirth);
    }
    private static void WriteOwnedJson(string root,string leaf,object value)
    {
        NoReparse(root);if(leaf.Contains('/')||leaf.Contains('\\'))throw new ArgumentException("Owned receipt basename required.");
        string dest=Path.Combine(root,leaf),tmp=dest+"."+Guid.NewGuid().ToString("N")+".pending";
        var bytes=JsonSerializer.SerializeToUtf8Bytes(value);
        try{using(var f=new FileStream(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None)){f.Write(bytes);f.Flush(true);} File.Move(tmp,dest,false);}
        finally{if(File.Exists(tmp))File.Delete(tmp);}
    }
    private static async Task WaitGuardianDuring(HostPlan p,TunAdapterIdentity owned,RuntimeBundle bundle,CancellationToken token)
    {
        var ip=bundle.TunAddresses?.FakeIpv4Range.Split('/')[0]??throw new IOException("Expected TUN address absent.");
        var bytes=IPAddress.Parse(ip).GetAddressBytes();
        if(bytes.Length!=4||bytes[0]!=198||bytes[1]!=19||bytes[2]%64!=0||bytes[3]!=1||!Guid.TryParse(owned.Id,out _))
            throw new IOException("Expected exact owned /30 address and GUID absent.");
        bytes[3]=2;var gateway=new IPAddress(bytes).ToString();
        WriteOwnedJson(p.Root,"tun-ready.json",new{nonce=p.Nonce,planSha=p.Sha,ownedIndex=owned.Ipv4Index,adapterId=owned.Id,ipv4=ip,gateway,tick=DateTimeOffset.UtcNow.ToString("O")});
        using var limit=CancellationTokenSource.CreateLinkedTokenSource(token);limit.CancelAfter(TimeSpan.FromSeconds(6));
        var path=Path.Combine(p.Root,"during.json");
        while(!File.Exists(path)){RequireGuardian(p,10);await Task.Delay(100,limit.Token);}
        using var evidence=ReadOwnedJson(path);var e=evidence.RootElement;
        if(e.GetProperty("nonce").GetString()!=p.Nonce||e.GetProperty("planSha").GetString()!=p.Sha||
           e.GetProperty("ownedIndex").GetInt32()!=owned.Ipv4Index||!e.GetProperty("defaultRoutesUnchanged").GetBoolean()||
           !e.GetProperty("ownedAdapterExact").GetBoolean()||!e.GetProperty("ownedRouteExact").GetBoolean()||
           !e.GetProperty("physicalDnsProxyUnchanged").GetBoolean())throw new IOException("Independent during-route proof rejected.");
        RequireGuardian(p,10);
    }

    private static void RestrictFixture(RuntimeBundle bundle,string dnsEndpoint)
    {
        var yaml=new YamlStream();using(var f=File.OpenText(bundle.ConfigPath))yaml.Load(f);
        var root=(YamlMappingNode)yaml.Documents.Single().RootNode;
        string Scalar(YamlMappingNode n,string key)=>((YamlScalarNode)n.Children[new YamlScalarNode(key)]).Value!;
        if(!bundle.RequiresTun||!root.Children.ContainsKey(new YamlScalarNode("tun"))||
            Scalar(root,"bind-address")!="127.0.0.1"||Scalar(root,"allow-lan")!="false"||Scalar(root,"mode")!="rule"||
            Scalar(root,"geo-auto-update")!="false"||Scalar(root,"ipv6")!="true")
            throw new InvalidDataException("Unexpected generated TUN proxy configuration.");
        var tun=(YamlMappingNode)root.Children[new YamlScalarNode("tun")];
        if(Scalar(tun,"enable")!="true"||Scalar(tun,"device")!=bundle.TunDevice||
           Scalar(tun,"stack")!="mixed"||Scalar(tun,"auto-route")!="true"||
           Scalar(tun,"auto-detect-interface")!="true"||Scalar(tun,"strict-route")!="true"||
           tun.Children.ContainsKey(new YamlScalarNode("route-address"))||
           tun.Children.Keys.OfType<YamlScalarNode>().Any(k=>k.Value?.Contains("route-address",StringComparison.Ordinal)==true))
            throw new InvalidDataException("Unexpected generated route controls.");
        // Read exact production defaults first. Disable auto-route and
        // strict-route ONLY in this isolated fixture: pinned upstream avoids
        // global resolver flush, new adapter resolver, and dynamic WFP block
        // when auto-route=false. Guardian creates one owned ActiveStore /32.
        tun.Children[new YamlScalarNode("auto-route")]=new YamlScalarNode("false");
        tun.Children[new YamlScalarNode("strict-route")]=new YamlScalarNode("false");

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
    private static async Task<RelayReceipt> RelayAsync(TcpListener listener,string auth,PhysicalRoute route,CancellationToken token)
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
        BindPhysical(target.Client,route);
        await target.ConnectAsync(IPAddress.Parse(PublicIP),443,token);
        RequirePhysical(target.Client,route);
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
    [DllImport("Ws2_32.dll",ExactSpelling=true)]
    private static extern int setsockopt(SafeSocketHandle socket,int level,int option,ref int value,int length);
    [DllImport("Ws2_32.dll",ExactSpelling=true)]
    private static extern int getsockopt(SafeSocketHandle socket,int level,int option,out int value,ref int length);
    [DllImport("Ws2_32.dll",ExactSpelling=true)]private static extern int WSAGetLastError();

    private const int IpLevel=0,IpUnicastIf=31;
    private sealed record PhysicalRoute(uint Index,IPAddress Address);
    internal static int EncodeIpv4Interface(uint index)
    {
        if(index is 0 or >0xFFFFFF)throw new ArgumentOutOfRangeException(nameof(index));
        return IPAddress.HostToNetworkOrder((int)index);
    }
    internal static byte[] Sockaddr(IPAddress address)
    {
        byte[] sockaddr=new byte[128];
        if(address.AddressFamily==AddressFamily.InterNetwork)
        {System.Buffers.Binary.BinaryPrimitives.WriteUInt16LittleEndian(sockaddr,2);address.GetAddressBytes().CopyTo(sockaddr,4);}
        else if(address.AddressFamily==AddressFamily.InterNetworkV6)
        {System.Buffers.Binary.BinaryPrimitives.WriteUInt16LittleEndian(sockaddr,23);address.GetAddressBytes().CopyTo(sockaddr,8);}
        else throw new ArgumentException("Unsupported IP family.");
        return sockaddr;
    }
    private static uint Best(IPAddress address)
    {
        var pinned=GCHandle.Alloc(Sockaddr(address),GCHandleType.Pinned);
        try {if(GetBestInterfaceEx(pinned.AddrOfPinnedObject(),out uint index)!=0||index==0)throw new IOException("Exact best route unavailable.");return index;}
        finally{pinned.Free();}
    }
    private static void BindPhysical(Socket socket,PhysicalRoute route)
    {
        int option=EncodeIpv4Interface(route.Index);
        if(setsockopt(socket.SafeHandle,IpLevel,IpUnicastIf,ref option,4)!=0)throw new SocketException(WSAGetLastError());
        int length=4;
        if(getsockopt(socket.SafeHandle,IpLevel,IpUnicastIf,out int index,ref length)!=0)throw new SocketException(WSAGetLastError());
        if(length!=4||index!=route.Index)throw new IOException("Bound physical interface readback mismatch.");
        socket.Bind(new IPEndPoint(route.Address,0));
    }
    private static void RequirePhysical(Socket socket,PhysicalRoute route)
    {
        int length=4;
        if(getsockopt(socket.SafeHandle,IpLevel,IpUnicastIf,out int index,ref length)!=0)throw new SocketException(WSAGetLastError());
        if(length!=4||index!=route.Index||socket.LocalEndPoint is not IPEndPoint local||!local.Address.Equals(route.Address))
            throw new IOException("Physical egress source or interface changed.");
    }
    private static async Task<PhysicalRoute> DiscoverPhysical(CancellationToken token)
    {
        var ip=IPAddress.Parse(ControlIP);var index=Best(ip);
        if(Best(IPAddress.Parse(PublicIP))!=index)throw new IOException("Public target and independent control do not share the same original physical interface.");
        // Do not ourselves leave a live 1.1.1.1 socket before the guardian's
        // exact public destination-in-use preflight.
        using var first=new TcpClient(AddressFamily.InterNetwork);await first.ConnectAsync(ip,443,token);
        if(first.Client.LocalEndPoint is not IPEndPoint local||IPAddress.IsLoopback(local.Address))throw new IOException("Missing physical public egress address.");
        var adapters=NetworkInterface.GetAllNetworkInterfaces().Where(n=>n.OperationalStatus==OperationalStatus.Up&&n.Supports(NetworkInterfaceComponent.IPv4)&&
            n.GetIPProperties().GetIPv4Properties()?.Index==index&&n.GetIPProperties().UnicastAddresses.Any(a=>a.Address.Equals(local.Address))).ToArray();
        if(adapters.Length!=1||adapters[0].NetworkInterfaceType==NetworkInterfaceType.Loopback||adapters[0].Name.Equals("WeaveTun",StringComparison.OrdinalIgnoreCase))
            throw new IOException("Ambiguous physical interface.");
        var route=new PhysicalRoute(index,local.Address);
        using var control=new TcpClient(AddressFamily.InterNetwork);BindPhysical(control.Client,route);await control.ConnectAsync(ip,443,token);RequirePhysical(control.Client,route);
        return route;
    }
    private sealed record ControlSnapshot(uint Interface,string GatewayDns,string UserProxy);
    [System.Runtime.Versioning.SupportedOSPlatform("windows")]
    private static ControlSnapshot ReadControl(string? ownedAdapter=null)
    {
        if(!OperatingSystem.IsWindows())throw new PlatformNotSupportedException();
        uint index=Best(IPAddress.Parse(ControlIP));
        var rows=NetworkInterface.GetAllNetworkInterfaces()
          .Where(n=>ownedAdapter is null||!n.Id.Equals(ownedAdapter,StringComparison.Ordinal))
          .OrderBy(n=>n.Id,StringComparer.Ordinal).Select(n=>{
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

    [Fact]
    public void ExactWindowsIpv4SocketAbiAndAddressFamily()
    {
        Assert.Equal(new byte[]{0,0,1,2},BitConverter.GetBytes(EncodeIpv4Interface(258)));
        Assert.ThrowsAny<ArgumentOutOfRangeException>(()=>EncodeIpv4Interface(0));
        Assert.ThrowsAny<ArgumentOutOfRangeException>(()=>EncodeIpv4Interface(0x1000000));
        Assert.Equal(new byte[]{2,0,0,0,1,1,1,1},Sockaddr(IPAddress.Parse(PublicIP))[..8]);
        var v6=Sockaddr(IPAddress.Parse("2606:4700:4700::1111"));
        Assert.Equal(new byte[]{23,0,0,0,0,0,0,0},v6[..8]);
        Assert.Equal(IPAddress.Parse("2606:4700:4700::1111").GetAddressBytes(),v6[8..24]);
    }

    private sealed record DnsReceipt(int Http,string[] PublicA,long ElapsedMs);
    private static async Task<DnsReceipt> ProbeAsync(Uri destination,CancellationToken token)
    {
        if(destination!=PublicDoH&&destination!=ControlDoH)throw new InvalidOperationException("Unexpected fixed destination.");
        using var handler=new SocketsHttpHandler{UseProxy=false,AllowAutoRedirect=false,UseCookies=false,ConnectTimeout=TimeSpan.FromSeconds(10)};
        using var http=new HttpClient(handler);
        using var request=new HttpRequestMessage(HttpMethod.Get,destination);
        request.Headers.Accept.ParseAdd("application/dns-json");request.Headers.ConnectionClose=true;
        var watch=System.Diagnostics.Stopwatch.StartNew();
        using var reply=await http.SendAsync(request,HttpCompletionOption.ResponseHeadersRead,token);
        if(reply.StatusCode!=HttpStatusCode.OK||reply.RequestMessage?.RequestUri!=destination||
           reply.Content.Headers.ContentType?.MediaType!="application/dns-json")throw new IOException("Neutral HTTPS/DoH response rejected.");
        using var stream=await reply.Content.ReadAsStreamAsync(token);using var bytes=new MemoryStream();
        var buffer=new byte[4096];while(true){var count=await stream.ReadAsync(buffer,token);if(count==0)break;
            if(bytes.Length+count>MaxAnswer)throw new IOException("Neutral response cap.");bytes.Write(buffer,0,count);}
        return new((int)reply.StatusCode,ExactDns(bytes.ToArray()),watch.ElapsedMilliseconds);
    }

    // Mihomo v1.19.30 listener/config/tun.go has `strict-route,omitempty`
    // for the bool field. The intentionally false scoped mode is serialized
    // without this key. Only this pinned field may use the omission default;
    // auto-route is not omitempty and remains an explicit, required false.
    private static TunCoreIpv6Configuration? ParseScopedEffectiveConfiguration(JsonElement root, int mixedPort,
        string device, string ipv4, string ipv6, out string check)
    {
        check = "root";
        if (root.ValueKind != JsonValueKind.Object) return null;
        check = "mixed-port";
        if (!root.TryGetProperty("mixed-port", out var port) || port.ValueKind != JsonValueKind.Number ||
            !port.TryGetInt32(out int actualPort) || actualPort != mixedPort) return null;
        check = "ipv6";
        if (!root.TryGetProperty("ipv6", out var ipv6Flag) || ipv6Flag.ValueKind != JsonValueKind.True) return null;
        check = "tun";
        if (!root.TryGetProperty("tun", out var tun) || tun.ValueKind != JsonValueKind.Object) return null;
        bool Match(string key, JsonValueKind kind) => tun.TryGetProperty(key, out var value) && value.ValueKind == kind;
        bool Text(string key, string expected) => Match(key, JsonValueKind.String) && tun.GetProperty(key).GetString() == expected;
        bool Prefix(JsonElement value, string expected) => value.ValueKind == JsonValueKind.Array &&
            value.GetArrayLength() == 1 && value[0].ValueKind == JsonValueKind.String && value[0].GetString() == expected;
        check = "enable"; if (!Match("enable", JsonValueKind.True)) return null;
        check = "device"; if (!Text("device", device)) return null;
        check = "stack"; if (!Text("stack", "Mixed")) return null;
        check = "auto-route"; if (!Match("auto-route", JsonValueKind.False)) return null;
        check = "strict-route";
        if (tun.TryGetProperty("strict-route", out var strict) && strict.ValueKind != JsonValueKind.False) return null;
        check = "auto-detect-interface"; if (!Match("auto-detect-interface", JsonValueKind.True)) return null;
        check = "inet4-address";
        if (!tun.TryGetProperty("inet4-address", out var a4) || !Prefix(a4, ipv4)) return null;
        check = "inet6-address";
        if (!tun.TryGetProperty("inet6-address", out var a6) || a6.ValueKind == JsonValueKind.Array && a6.GetArrayLength() == 0)
        { check = "suppressed"; return TunCoreIpv6Configuration.Suppressed; }
        if (!Prefix(a6, ipv6)) return null;
        check = "configured"; return TunCoreIpv6Configuration.Configured;
    }

    private static (TunCoreIpv6Configuration? Effective, string Check) ParseScopedEffectiveJson(
        ReadOnlyMemory<byte> bytes, int mixedPort, string device, string ipv4, string ipv6)
    {
        if (bytes.Length == 0 || bytes.Length > MaxAnswer) return (null, "body-size");
        try
        {
            using var json = JsonDocument.Parse(bytes, new JsonDocumentOptions { AllowDuplicateProperties = false });
            var effective = ParseScopedEffectiveConfiguration(json.RootElement, mixedPort, device, ipv4, ipv6, out var check);
            return (effective, check);
        }
        catch (JsonException) { return (null, "json"); }
    }

    [Fact]
    public void ExactScopedControllerContractRejectsUnsafeAndMalformedConfiguration()
    {
        const string before = """{"mixed-port":32123,"ipv6":true,"tun":{"enable":true,"device":"WeaveTun","stack":"Mixed","auto-route":false,"auto-detect-interface":true,"inet4-address":["198.19.64.1/30"]""";
        const string suffix = "}}";
        const string explicitFalse = ",\"strict-route\":false";
        const string v6 = ",\"inet6-address\":[\"fdfe:dcba:9876::1/126\"]";
        (TunCoreIpv6Configuration? Effective, string Check) Parse(string text) => ParseScopedEffectiveJson(
            Encoding.UTF8.GetBytes(text), 32123, "WeaveTun", "198.19.64.1/30", "fdfe:dcba:9876::1/126");
        foreach (var text in new[] { before + suffix, before + explicitFalse + suffix,
            before + ",\"inet6-address\":[]"+suffix })
            Assert.True(Parse(text) == (TunCoreIpv6Configuration.Suppressed, "suppressed"));
        foreach (var text in new[] { before + v6 + suffix, before + explicitFalse + v6 + suffix })
            Assert.True(Parse(text) == (TunCoreIpv6Configuration.Configured, "configured"));
        foreach (var pair in new (string Text, string Check)[] {
            (before + ",\"strict-route\":true" + suffix, "strict-route"),
            (before + ",\"strict-route\":null" + suffix, "strict-route"),
            (before + ",\"strict-route\":\"false\"" + suffix, "strict-route"),
            (before + explicitFalse + explicitFalse + suffix, "json"),
            (before + ",\"inet6-address\":null" + suffix, "inet6-address"),
            (before + ",\"inet6-address\":\"bad\"" + suffix, "inet6-address"),
            (before + v6.Replace("/126", "/64") + suffix, "inet6-address"),
            (before + ",\"inet6-address\":[0]" + suffix, "inet6-address"),
            (before.Replace("\"auto-route\":false,", "") + suffix, "auto-route"),
            (before.Replace("\"auto-route\":false", "\"auto-route\":true") + suffix, "auto-route"),
            (before.Replace("\"auto-route\":false", "\"auto-route\":null") + suffix, "auto-route"),
            (before.Replace("\"auto-detect-interface\":true", "\"auto-detect-interface\":false") + suffix, "auto-detect-interface"),
            (before.Replace("\"enable\":true", "\"enable\":false") + suffix, "enable"),
            (before.Replace("WeaveTun", "Other") + suffix, "device"),
            (before.Replace("Mixed", "System") + suffix, "stack"),
            (before.Replace("32123", "32124") + suffix, "mixed-port"),
            (before.Replace("\"mixed-port\":32123,", "") + suffix, "mixed-port"),
            (before.Replace("\"mixed-port\":32123", "\"mixed-port\":\"32123\"") + suffix, "mixed-port"),
            (before.Replace("\"ipv6\":true", "\"ipv6\":false") + suffix, "ipv6"),
            (before.Replace("\"ipv6\":true,", "") + suffix, "ipv6"),
            (before.Replace("198.19.64.1/30", "198.19.64.1/32") + suffix, "inet4-address"),
            (before.Replace("[\"198.19.64.1/30\"]", "[]") + suffix, "inet4-address"),
            (before.Replace("[\"198.19.64.1/30\"]", "null") + suffix, "inet4-address"),
            ("{}", "mixed-port"), ("[]", "root"), ("{", "json"), ("", "body-size"),
            (new string(' ', MaxAnswer+1), "body-size"),
            ("{\"mixed-port\":32123,\"ipv6\":true,\"tun\":null}", "tun"),
        })
            Assert.True(Parse(pair.Text) == (null, pair.Check));
    }

    private static async Task<(TunCoreIpv6Configuration? Effective, string Check)> ScopedEffectiveConfiguration(RuntimeBundle bundle,CancellationToken token)
    {
        using var handler=new SocketsHttpHandler{UseProxy=false,AllowAutoRedirect=false};
        using var http=new HttpClient(handler){Timeout=TimeSpan.FromSeconds(2),MaxResponseContentBufferSize=MaxAnswer};
        using var request=new HttpRequestMessage(HttpMethod.Get,$"http://127.0.0.1:{bundle.ControllerPort}/configs");
        request.Headers.Authorization=new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer",bundle.ControllerSecret);
        using var response=await http.SendAsync(request,token);
        if(response.StatusCode!=HttpStatusCode.OK)return (null,"http");
        var bytes=await response.Content.ReadAsByteArrayAsync(token);
        var space=bundle.TunAddresses!;
        return ParseScopedEffectiveJson(bytes,bundle.MixedPort,bundle.TunDevice,
            space.FakeIpv4Range.Split('/')[0]+"/30",space.Ipv6Address);
    }

    private static Process StartScopedCore(HostPlan p,RuntimeBundle b)
    {
        RequireGuardian(p,25);
        LocalMixedPort.EnsureAvailable(b.MixedPort);
        var si=new ProcessStartInfo(p.Core){WorkingDirectory=b.Directory,UseShellExecute=false,CreateNoWindow=true,
            RedirectStandardOutput=true,RedirectStandardError=true};
        foreach(string arg in new[]{"-d",b.Directory,"-f",b.ConfigPath})si.ArgumentList.Add(arg);
        var q=new Process{StartInfo=si};
        // Drain only; do not persist raw core config or diagnostic logs which
        // may contain even this one-use synthetic authentication material.
        q.OutputDataReceived+=(_,_)=>{};q.ErrorDataReceived+=(_,_)=>{};
        bool begun=false;
        try{begun=q.Start();if(!begun)throw new IOException("Scoped core did not start.");
            q.BeginOutputReadLine();q.BeginErrorReadLine();return q;}
        catch{if(begun&&!q.HasExited){try{q.Kill(true);q.WaitForExit(5000);}catch(Exception){}}
            q.Dispose();throw;}
    }

    [Fact]
    public async Task ActualScopedShippingTunCarriesPublicIpv4TlsDoHWhenGuardianArmed()
    {
        var plan=HostedCore();
        if(!OperatingSystem.IsWindows())throw new PlatformNotSupportedException();
        using var deadline=new CancellationTokenSource(TimeSpan.FromSeconds(35));var token=deadline.Token;
        if(Directory.Exists(plan.Session)||File.Exists(plan.Session))throw new IOException("Preexisting session.");
        if(NetworkInterface.GetAllNetworkInterfaces().Any(n=>n.Name.Equals("WeaveTun",StringComparison.OrdinalIgnoreCase)))throw new IOException("Preexisting TUN: no mutation.");
        var physical=await DiscoverPhysical(token);var baselineControl=ReadControl();
        var directBefore=await ProbeAsync(ControlDoH,token);
        var v6Uri=new Uri("https://[2606:4700:4700::1111]/dns-query?name=example.com&type=A");
        bool directV6;using(var lease=ReadOwnedJson(Path.Combine(plan.Root,"plan.json"),plan.Sha))directV6=lease.RootElement.GetProperty("ipv6BaselineProved").GetBoolean();
        uint? originalV6=directV6?Best(IPAddress.Parse("2606:4700:4700::1111")):null;
        DnsReceipt? directV6During=null,directV6After=null;
        using var dns=new UdpClient(new IPEndPoint(IPAddress.Loopback,0));string dnsEndpoint=$"127.0.0.1:{((IPEndPoint)dns.Client.LocalEndPoint!).Port}";
        using var relay=new TcpListener(IPAddress.Loopback,0);relay.Start();
        int port=((IPEndPoint)relay.LocalEndpoint).Port,mixed=0;
        var secret="fixture-"+plan.Nonce;var auth="Basic "+Convert.ToBase64String(Encoding.ASCII.GetBytes(FixtureUser+":"+secret));
        using var relayLifetime=CancellationTokenSource.CreateLinkedTokenSource(token);
        Task<RelayReceipt>? witness=null;bool started=false,stopped=false,cleaned=false;Process? core=null;MihomoController? controller=null;
        try
        {
            using var importer=new SubscriptionImporter();
            var record=importer.ImportText("public-tun","inline://public-tun",
                $"proxies: [{{name: fixture,type: http,server: 127.0.0.1,port: {port},username: {FixtureUser},password: {secret}}}]");
            var bundle=new MihomoConfigBuilder().Build([record],[],record.Id,record.Nodes.Single().Id,
                new WindowsNetworkOptions{EnableTun=true,Ipv6Enabled=true,RoutingMode=RoutingMode.Global},plan.Session);
            mixed=bundle.MixedPort;RestrictFixture(bundle,dnsEndpoint);
            RequireGuardian(plan,30);
            await using(var validator=new MihomoProcess(plan.Core))
                if(!(await validator.ValidateConfigAsync(bundle,token)).IsValid)throw new IOException("Scoped fixture configuration invalid.");
            core=StartScopedCore(plan,bundle);started=true;
            controller=new MihomoController(bundle);
            TunCoreIpv6Configuration? effective=null;TunAdapterIdentity? owned=null;
            var ready=Stopwatch.StartNew();string configurationCheck="not-sampled",adapterCheck="not-sampled";int attempts=0;
            try
            {
                while(ready.ElapsedMilliseconds<8500){
                    RequireGuardian(plan,20);if(core.HasExited)throw new IOException("Scoped core exited.");
                    attempts++;effective=null;owned=null;adapterCheck="not-sampled";
                    try{(effective,configurationCheck)=await ScopedEffectiveConfiguration(bundle,token);}
                    catch(HttpRequestException){configurationCheck="transport";}
                    catch(TaskCanceledException)when(!token.IsCancellationRequested){configurationCheck="transport-timeout";}
                    if(effective is not null)
                    {
                        var state=TunReadiness.CheckAdapter(bundle,effective.Value,out owned);
                        adapterCheck=state switch { "" when owned is not null => "ready",
                            "TUN adapter" => "adapter", "TUN IPv4 address" => "ipv4",
                            "TUN IPv6 address" => "ipv6", "TUN configuration" => "configuration", _ => "unknown" };
                        if(adapterCheck=="ready")break;
                    }
                    await Task.Delay(150,token);
                }
            }
            finally
            {
                output.WriteLine("CLOUD_SCOPED_TUN_READINESS "+JsonSerializer.Serialize(new
                { attempts, configurationCheck, adapterCheck, elapsedMs=ready.ElapsedMilliseconds }));
            }
            if(effective is null||owned is null)throw new IOException("Actual scoped TUN adapter or controller not ready.");
            if(owned.Ipv4Index==physical.Index||Best(IPAddress.Parse(PublicIP))!=physical.Index||Best(IPAddress.Parse(ControlIP))!=baselineControl.Interface||ReadControl(owned.Id)!=baselineControl)
                throw new IOException("Control route changed before exact owned /32.");
            await WaitGuardianDuring(plan,owned,bundle,token);
            if(Best(IPAddress.Parse(PublicIP))!=owned.Ipv4Index||Best(IPAddress.Parse(ControlIP))!=baselineControl.Interface||ReadControl(owned.Id)!=baselineControl)
                throw new IOException("Exact native /32 or management control mismatch.");
            var baseline=(await controller.ReadTrafficFrameAsync(token)).Totals??throw new IOException("Missing real core totals.");
            witness=RelayAsync(relay,auth,physical,relayLifetime.Token);
            var publicViaTun=await ProbeAsync(PublicDoH,token);var transit=await witness;
            if(!transit.Authenticated||transit.Remote!=PublicIP||transit.Sent<=0||transit.Received<=0)throw new IOException("Real native transit missing.");
            var directDuring=await ProbeAsync(ControlDoH,token);
            if(directV6){if(Best(IPAddress.Parse("2606:4700:4700::1111"))!=originalV6)throw new IOException("Physical direct IPv6 changed.");
                directV6During=await ProbeAsync(v6Uri,token);}
            if(ReadControl(owned.Id)!=baselineControl||Best(IPAddress.Parse(PublicIP))!=owned.Ipv4Index||
               TunReadiness.CheckAdapter(bundle,effective.Value,out var after)!=""||!TunReadiness.SameIdentity(owned,after))
                throw new IOException("Owned TUN or physical control changed during actual transit.");
            long afterDown=0,afterUp=0;
            for(int i=0;i<5;i++){var totals=(await controller.ReadTrafficFrameAsync(token)).Totals??throw new IOException("Missing core totals.");
                afterDown=totals.Download;afterUp=totals.Upload;
                if(afterDown>baseline.Download&&afterUp>baseline.Upload)break;await Task.Delay(200,token);}
            if(afterDown<=baseline.Download||afterUp<=baseline.Upload)throw new IOException("No actual core traffic increase.");
            // Exact real core's owned TUN shutdown API, then bounded owned
            // process retirement. No fake shipping strict readiness claim.
            await controller.DisableTunAsync(token);
            if(!core.HasExited){core.Kill(true);await core.WaitForExitAsync(token);}stopped=core.HasExited;
            if(!stopped)throw new IOException("Owned core retained.");
            using(var probe=new TcpClient()){try{await probe.ConnectAsync(IPAddress.Loopback,mixed,token);throw new IOException("Owned mixed listener retained.");}
                catch(SocketException e)when(e.SocketErrorCode==SocketError.ConnectionRefused){}}
            var retired=Stopwatch.StartNew();
            while(retired.ElapsedMilliseconds<5000&&NetworkInterface.GetAllNetworkInterfaces().Any(n=>n.Name.Equals(bundle.TunDevice,StringComparison.OrdinalIgnoreCase)))
                await Task.Delay(150,token);
            if(NetworkInterface.GetAllNetworkInterfaces().Any(n=>n.Name.Equals(bundle.TunDevice,StringComparison.OrdinalIgnoreCase))||
               Best(IPAddress.Parse(PublicIP))!=physical.Index||ReadControl()!=baselineControl)throw new IOException("Owned adapter or control not restored.");
            var directAfter=await ProbeAsync(ControlDoH,token);
            if(directV6){if(Best(IPAddress.Parse("2606:4700:4700::1111"))!=originalV6)throw new IOException("Physical direct IPv6 not restored.");
                directV6After=await ProbeAsync(v6Uri,token);}
            Directory.Delete(plan.Session,true);cleaned=!Directory.Exists(plan.Session);if(!cleaned)throw new IOException("Session retained.");
            output.WriteLine("CLOUD_SCOPED_TUN_ACTUAL "+JsonSerializer.Serialize(new{scope="exact shipping core/config-builder public IPv4 packet TUN; manual owned /32 only; production strict gate not exercised",coreSha=CoreSHA,
                directBefore,directDuring,publicViaTun,directAfter,transit,beforeDown=baseline.Download,beforeUp=baseline.Upload,afterDown,afterUp,
                actualTunSelected=true,physicalRelayBound=true,ownedIdentityStable=true,physicalControlUnchanged=true,
                adapterAbsentAfter=true,mixedEndpointClosed=true,started,stopped,cleaned,tunIpv6AddressState=effective.ToString(),
                scopedAutoRoute=false,scopedStrictRoute=false,directIpv6Baseline=directV6,directV6During,directV6After,publicIpv6Transit=false,systemProxy=false,independentGuest=false,externalManagementInterrupted="not-exercised"}));
        }
        finally
        {
            relayLifetime.Cancel();relay.Stop();if(witness is not null)try{await witness;}catch(Exception){}
            if(core is not null){using var cleanup=new CancellationTokenSource(TimeSpan.FromSeconds(10));
                if(!core.HasExited&&controller is not null)try{await controller.DisableTunAsync(cleanup.Token);}catch(Exception){}
                if(!core.HasExited)try{core.Kill(true);await core.WaitForExitAsync(cleanup.Token);}catch(Exception){}
                stopped=core.HasExited;core.Dispose();}
            controller?.Dispose();
            if(Directory.Exists(plan.Session)&&(!started||stopped))try{Directory.Delete(plan.Session,true);}catch(IOException){}
            output.WriteLine("CLOUD_SCOPED_TUN_CLEANUP "+JsonSerializer.Serialize(new{started,stopped,folderAbsent=!Directory.Exists(plan.Session),relayStopped=true}));
        }
    }
}
internal static class CloudPublicTunHeaderExtensions
{
 internal static bool AnyNonAscii(this ReadOnlySpan<byte> bytes){foreach(byte b in bytes)if(b>127)return true;return false;}
}
