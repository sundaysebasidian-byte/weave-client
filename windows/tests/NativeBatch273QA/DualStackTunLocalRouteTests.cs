using System.Buffers.Binary;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Numerics;
using System.Security.Cryptography;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using Weave.Windows.TestFixtures;
using Xunit.Abstractions;
using YamlDotNet.RepresentationModel;

namespace Weave.Windows.Core.Tests;

// Test-only addition to the existing serialized hosted TUN collection. The
// documentation destinations are never external origins: a local authenticated
// relay terminates both requests and supplies uniquely tagged synthetic bodies.
// No explicit HTTP proxy, no interface binding, no system trust or host changes.
[Collection("Native data path")]
public sealed class DualStackTunLocalRouteTests(ITestOutputHelper output)
{
    private static readonly IPAddress DocumentationV4 = IPAddress.Parse("198.51.100.42");
    private static readonly IPAddress DocumentationV6 = IPAddress.Parse("2001:db8::42");
    private const int TargetPort = 80;

    // sockaddr_storage-sized zeroed buffer, native-endian AF, network address
    // bytes, zero port/flow/scope. Only these two fixed approved test addresses.
    internal static byte[] DocumentationSockaddr(IPAddress destination)
    {
        if (!destination.Equals(DocumentationV4) && !destination.Equals(DocumentationV6))
            throw new ArgumentException("Only exact local-fixture documentation destinations.");
        var result = new byte[128];
        if (destination.AddressFamily == AddressFamily.InterNetwork)
        {
            BinaryPrimitives.WriteUInt16LittleEndian(result, 2);
            destination.GetAddressBytes().CopyTo(result, 4);
        }
        else
        {
            if (destination.IsIPv4MappedToIPv6 || destination.ScopeId != 0)
                throw new ArgumentException("Unscoped actual IPv6 only.");
            BinaryPrimitives.WriteUInt16LittleEndian(result, 23);
            destination.GetAddressBytes().CopyTo(result, 8);
        }
        return result;
    }

    [Fact]
    public void DocumentationSockaddrUsesExactNativeWindowsLayoutAndRejectsOtherTargets()
    {
        var v4 = DocumentationSockaddr(DocumentationV4);
        var v6 = DocumentationSockaddr(DocumentationV6);
        Assert.Equal(128, v4.Length);
        Assert.Equal(128, v6.Length);
        Assert.Equal(new byte[] { 2, 0, 0, 0, 198, 51, 100, 42 }, v4[..8]);
        Assert.Equal(new byte[] { 23, 0, 0, 0, 0, 0, 0, 0, 0x20, 0x01, 0x0d, 0xb8 }, v6[..12]);
        Assert.Equal(DocumentationV6.GetAddressBytes(), v6[8..24]);
        Assert.All(v4[8..], b => Assert.Equal((byte)0, b));
        Assert.All(v6[24..], b => Assert.Equal((byte)0, b));
        Assert.Throws<ArgumentException>(() => DocumentationSockaddr(IPAddress.Loopback));
        Assert.Throws<ArgumentException>(() => DocumentationSockaddr(IPAddress.IPv6Loopback));
        Assert.Throws<ArgumentException>(() => DocumentationSockaddr(IPAddress.Parse("198.51.100.43")));
        Assert.Throws<ArgumentException>(() => DocumentationSockaddr(DocumentationV4.MapToIPv6()));
    }

    [DllImport("iphlpapi.dll", ExactSpelling = true)]
    private static extern uint GetBestInterfaceEx(IntPtr destinationAddress, out uint bestIfIndex);

    // Read-only selected destination interface query, no route writes.
    private static uint? BestInterface(IPAddress destination)
    {
        if (!OperatingSystem.IsWindows()) throw new PlatformNotSupportedException();
        var bytes = DocumentationSockaddr(destination);
        var pin = GCHandle.Alloc(bytes, GCHandleType.Pinned);
        try
        {
            var status = GetBestInterfaceEx(pin.AddrOfPinnedObject(), out var index);
            if (status == 0 && index != 0) return index;
            if (status == 1231 || status == 1168) return null; // network unreachable/not found
            throw new IOException("Best-interface read-only query failed: Win32 " + status);
        }
        finally { pin.Free(); }
    }

    private sealed record AdapterProof(string Id, uint V4Index, uint V6Index, HashSet<IPAddress> LocalAddresses);
    private static AdapterProof RequireTunAdapter(RuntimeBundle bundle, IPAddress configuredV6)
    {
        var matches = NetworkInterface.GetAllNetworkInterfaces().Where(a =>
            a.Name.Equals(bundle.TunDevice, StringComparison.OrdinalIgnoreCase) && a.OperationalStatus == OperationalStatus.Up).ToArray();
        if (matches.Length != 1) throw new InvalidDataException("Exact one ready owned TUN interface required.");
        var adapter = matches[0];
        var properties = adapter.GetIPProperties();
        var v4 = properties.GetIPv4Properties()?.Index ?? 0;
        var v6 = properties.GetIPv6Properties()?.Index ?? 0;
        var local = properties.UnicastAddresses.Select(x => x.Address).ToHashSet();
        if (v4 <= 0 || v6 <= 0 || !local.Contains(configuredV6) ||
            !local.Any(a => a.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(a)))
            throw new InvalidDataException("Actual dual-stack TUN addresses and interface indexes required.");
        return new(adapter.Id, (uint)v4, (uint)v6, local);
    }

    private static AdapterProof RequireSelectedRoute(RuntimeBundle bundle, IPAddress configuredV6, AdapterProof expected, IPAddress destination)
    {
        var current = RequireTunAdapter(bundle, configuredV6);
        if (current.Id != expected.Id || current.V4Index != expected.V4Index || current.V6Index != expected.V6Index ||
            !current.LocalAddresses.SetEquals(expected.LocalAddresses))
            throw new InvalidDataException("Owned TUN identity/addresses changed.");
        var index = destination.AddressFamily == AddressFamily.InterNetwork ? expected.V4Index : expected.V6Index;
        if (BestInterface(destination) != index)
            throw new IOException("Actual destination best interface is not the owned TUN; no application request sent.");
        return current;
    }

    // Independent range arithmetic (not the production prefix matcher). Only the
    // disposable hosted body's actual snapshot reads OS adapters.
    private static bool Overlap(IPAddress a,int ap,IPAddress b,int bp)
    {
        if(a.AddressFamily!=b.AddressFamily)return false;
        int width=a.GetAddressBytes().Length*8;
        if(ap<0||bp<0||ap>width||bp>width)throw new InvalidDataException("Invalid attached prefix.");
        static (BigInteger Start,BigInteger End) Range(IPAddress ip,int prefix)
        {
            var bytes=ip.GetAddressBytes();int size=bytes.Length*8-prefix;
            var value=new BigInteger(bytes,isUnsigned:true,isBigEndian:true);
            var start=(value>>size)<<size;return(start,start+((BigInteger.One<<size)-1));
        }
        var ar=Range(a,ap);var br=Range(b,bp);
        return ar.Start<=br.End&&br.Start<=ar.End;
    }
    private static (IPAddress Address,int Length) Prefix(string text)
    {
        var p=text.Split('/');
        if(p.Length!=2||!IPAddress.TryParse(p[0],out var ip)||!int.TryParse(p[1],out int length)||
            length<0||length>ip.GetAddressBytes().Length*8)throw new InvalidDataException("Invalid configured CIDR.");
        return(ip,length);
    }
    [Fact]
    public void IndependentPrefixRangeOracleHandlesAttachedPoolOverlapAndBoundary()
    {
        var (v4,n4)=Prefix("198.19.0.1/18");var (v6,n6)=Prefix("fd57:6561:7665::1/126");
        Assert.True(Overlap(v4,n4,IPAddress.Parse("198.18.0.1"),15));
        Assert.False(Overlap(v4,n4,IPAddress.Parse("198.19.64.1"),18));
        Assert.True(Overlap(v6,n6,IPAddress.Parse("fd57:6561:7665::99"),64));
        Assert.False(Overlap(v6,n6,IPAddress.Parse("fd57:6561:7665:1::1"),64));
        Assert.False(Overlap(v4,n4,v6,n6));
        Assert.True(Overlap(v4,n4,IPAddress.Any,0));
        Assert.True(Overlap(v6,n6,IPAddress.IPv6Any,0));
        Assert.False(Overlap(v4,n4,IPAddress.Parse("198.19.64.0"),32));
    }
    private void VerifyActualAttachedPrefixes(string v4,string v6)
    {
        var (ip4,n4)=Prefix(v4);var(ip6,n6)=Prefix(v6);
        Assert.Equal(18,n4);Assert.Equal(126,n6);
        var interfaces=NetworkInterface.GetAllNetworkInterfaces();
        var rows=interfaces.SelectMany(x=>x.GetIPProperties().UnicastAddresses.Select(a=>(a.Address,a.PrefixLength))).ToArray();
        Assert.NotEmpty(rows);
        foreach(var row in rows)
        {
            Assert.False(Overlap(ip4,n4,row.Address,row.PrefixLength),"Actual selected IPv4 pool intersects attached prefix before TUN startup.");
            Assert.False(Overlap(ip6,n6,row.Address,row.PrefixLength),"Actual selected IPv6 pool intersects attached prefix before TUN startup.");
        }
        output.WriteLine($"PINNED_LOCAL_TUN_PREFIX_BOUNDARY ipv4Pool={v4} ipv6Pool={v6} attachedPrefixes={rows.Length} independentRangeDisjoint=true");
    }
    private IPAddress RestrictFixtureConfig(RuntimeBundle bundle, string dnsEndpoint, string healthName)
    {
        var yaml = new YamlStream();
        using (var input = File.OpenText(bundle.ConfigPath)) yaml.Load(input);
        var root = (YamlMappingNode)yaml.Documents[0].RootNode;
        var tun = (YamlMappingNode)root.Children[new YamlScalarNode("tun")];
        var address = ((YamlScalarNode)((YamlSequenceNode)tun.Children[new YamlScalarNode("inet6-address")]).Children.Single()).Value!;
        var v6 = IPAddress.Parse(address.Split('/')[0]);
        Assert.True(v6.AddressFamily == AddressFamily.InterNetworkV6 && !v6.IsIPv4MappedToIPv6 && v6.ScopeId == 0);
        Assert.Equal("true", ((YamlScalarNode)root.Children[new YamlScalarNode("ipv6")]).Value);
        var dns = (YamlMappingNode)root.Children[new YamlScalarNode("dns")];
        var fake4=((YamlScalarNode)dns.Children[new YamlScalarNode("fake-ip-range")]).Value!;
        // Fresh actual attached prefixes before launching any core or changing any route.
        VerifyActualAttachedPrefixes(fake4,address);
        foreach (var field in new[] { "default-nameserver", "nameserver", "proxy-server-nameserver" })
            dns.Children[new YamlScalarNode(field)] = new YamlSequenceNode(new YamlScalarNode(dnsEndpoint));
        var localHealth = $"http://{healthName}/health";
        int n = 0;
        void ReplaceUrls(YamlNode node)
        {
            if (node is YamlMappingNode map)
            {
                foreach (var k in map.Children.Keys.ToArray())
                    if (k is YamlScalarNode { Value: "url" }) { map.Children[k] = new YamlScalarNode(localHealth); n++; }
                    else ReplaceUrls(map.Children[k]);
            }
            else if (node is YamlSequenceNode seq) foreach (var child in seq.Children) ReplaceUrls(child);
        }
        ReplaceUrls(root); Assert.Equal(2, n);
        // Narrow only this synthetic fixture: no real upstream/destination
        // permission. Native production TUN settings remain unchanged.
        root.Children[new YamlScalarNode("rules")] = new YamlSequenceNode(
            new YamlScalarNode("IP-CIDR,198.51.100.42/32,DEFAULT,no-resolve"),
            new YamlScalarNode("IP-CIDR6,2001:db8::42/128,DEFAULT,no-resolve"),
            new YamlScalarNode($"DOMAIN,{healthName},REJECT"),
            new YamlScalarNode("IP-CIDR,127.0.0.1/32,DIRECT,no-resolve"),
            new YamlScalarNode("IP-CIDR6,::1/128,DIRECT,no-resolve"),
            new YamlScalarNode("MATCH,REJECT"));
        Assert.Equal("false", ((YamlScalarNode)root.Children[new YamlScalarNode("geo-auto-update")]).Value);
        using (var writer = File.CreateText(bundle.ConfigPath)) yaml.Save(writer, assignAnchors:false);
        var urls = Regex.Matches(File.ReadAllText(bundle.ConfigPath), @"https?://[^\s'""\]\},]+").Select(m => m.Value).ToArray();
        Assert.Equal(2, urls.Length); Assert.All(urls, x => Assert.Equal(localHealth, x));
        return v6;
    }

    private static string Authority(IPAddress a) =>
        a.AddressFamily == AddressFamily.InterNetworkV6 ? $"[{a}]:{TargetPort}" : $"{a}:{TargetPort}";

    private static string? HostedTunCore()
    {
        var path=ResolveHostedTunCore(OperatingSystem.IsWindows(),Environment.GetEnvironmentVariable("GITHUB_ACTIONS"),
            Environment.GetEnvironmentVariable("RUNNER_OS"),Environment.GetEnvironmentVariable("GITHUB_WORKSPACE"),
            Environment.GetEnvironmentVariable("WEAVE_TEST_CORE"),Environment.GetEnvironmentVariable("WEAVE_TEST_TUN"));
        if(path is null)return null;
        if(Environment.GetEnvironmentVariable("GITHUB_RUN_ATTEMPT")!="1"||Environment.GetEnvironmentVariable("GITHUB_REPOSITORY")!="sundaysebasidian-byte/weave-client")
            throw new InvalidOperationException("Exact first hosted owner run required.");
        var f=new FileInfo(path);Assert.Equal(50132992,f.Length);
        using var s=f.OpenRead();
        Assert.Equal("CF894375DBC00AB6708C1314AC35BBD29059F4C37F315353AACA7F1A9C566DE6",Convert.ToHexString(SHA256.HashData(s)));
        return path;
    }
    private static string OwnedNativeRoot(string nonce)
    {
        string? temp=Environment.GetEnvironmentVariable("RUNNER_TEMP");
        if(string.IsNullOrWhiteSpace(temp)||!Path.IsPathFullyQualified(temp))throw new InvalidOperationException("Exact hosted temp root required.");
        var full=Path.GetFullPath(temp);
        for(DirectoryInfo? p=new(full);p is not null;p=p.Parent)
            if(!p.Exists||p.Attributes.HasFlag(FileAttributes.ReparsePoint))throw new InvalidOperationException("Invalid hosted temp ancestry.");
        var result=Path.Combine(full,"weave-local-dualstack-"+nonce);
        if(File.Exists(result)||Directory.Exists(result))throw new IOException("Preexisting test-owned session.");
        return result;
    }

    private static string? ResolveHostedTunCore(bool windows, string? actions, string? runnerOs,
        string? workspace, string? core, string? tun)
    {
        bool hosted = string.Equals(actions, "true", StringComparison.OrdinalIgnoreCase);
        // Local developer test runs can omit this native fixture, never opt in
        // to route-changing work. An inconsistent Windows-host claim is an error.
        if (!windows || !hosted)
        {
            if (tun == "1" || (hosted && runnerOs == "Windows"))
                throw new InvalidOperationException("Disposable hosted Windows TUN fixture only.");
            return null;
        }
        // The exact ordinary workflow opts in. A broken/missing environment
        // must fail rather than produce an empty successful hosted xUnit row.
        if (runnerOs != "Windows" || tun != "1" || string.IsNullOrWhiteSpace(workspace) ||
            string.IsNullOrWhiteSpace(core) || !Path.IsPathFullyQualified(workspace) || !Path.IsPathFullyQualified(core))
            throw new InvalidOperationException("Hosted dual-stack fixture requires exact runner/workspace/core/TUN opt-in.");
        var root = Path.GetFullPath(workspace);
        var expected = Path.GetFullPath(Path.Combine(root, "windows", "src", "Weave.Windows", "runtime", "mihomo.exe"));
        if (!Directory.Exists(root) || !string.Equals(Path.GetFullPath(core), expected, StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("Hosted dual-stack core must be the exact workflow-bundled executable.");
        for (DirectoryInfo? dir = new(Path.GetDirectoryName(expected)!); dir is not null; dir = dir.Parent)
            if (!dir.Exists || (dir.Attributes & FileAttributes.ReparsePoint) != 0)
                throw new InvalidOperationException("Hosted bundled core ancestry missing or reparse.");
        var info = new FileInfo(expected);
        if (!info.Exists || (info.Attributes & FileAttributes.ReparsePoint) != 0 || info.Length <= 0)
            throw new InvalidOperationException("Hosted exact bundled core missing, empty, or reparse.");
        return expected;
    }

    [Fact]
    public void HostedTunCoreGateRequiresExactDisposableRunnerInputsAndBundledFile()
    {
        // Pure gate test. Only a fresh synthetic directory and a nonexecutable
        // byte are created; no native code, process, sockets or routes are used.
        var temp = Directory.CreateTempSubdirectory("weave-dualstack-gate-");
        try
        {
            string core = Path.Combine(temp.FullName, "windows", "src", "Weave.Windows", "runtime", "mihomo.exe");
            string workspace = temp.FullName;
            string? Gate(bool windows, string? actions, string? runnerOs, string? root, string? binary, string? tun) =>
                ResolveHostedTunCore(windows, actions, runnerOs, root, binary, tun);

            Assert.Null(Gate(false, "true", "Linux", null, null, null));
            Assert.Null(Gate(true, "false", "Windows", null, null, null));
            Assert.Null(Gate(true, null, null, null, null, "0"));
            Assert.Throws<InvalidOperationException>(() => Gate(false, "true", "Windows", workspace, core, null));
            Assert.Throws<InvalidOperationException>(() => Gate(false, "true", "Linux", workspace, core, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "false", "Windows", workspace, core, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, core, null));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, core, "0"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, core, "true"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "windows", workspace, core, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", null, workspace, core, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", null, core, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, null, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", "relative", core, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, "mihomo.exe", "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, core, "1"));
            Directory.CreateDirectory(Path.GetDirectoryName(core)!);
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, core, "1"));
            File.WriteAllBytes(core, []);
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, core, "1"));
            File.WriteAllBytes(core, [1]); // synthetic nonexecutable, never launched
            Assert.Equal(core, Gate(true, "true", "Windows", workspace, core, "1"));
            var other = Path.Combine(workspace, "other.exe");
            File.WriteAllBytes(other, [1]);
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", workspace, other, "1"));
            Assert.Throws<InvalidOperationException>(() => Gate(true, "true", "Windows", Path.GetDirectoryName(core), core, "1"));
        }
        finally { temp.Delete(recursive: true); }
    }

    [Fact]
    public async Task NoExplicitProxyIpv4AndIpv6UseSameActualTunAndLocalRelay()
    {
        var core = HostedTunCore();
        if (core is null) return; // non-hosted only; hosted requires all actual sentinels
        Assert.True(Socket.OSSupportsIPv6, "Required hosted IPv6 path unavailable");
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(55));
        var token = deadline.Token;
        var nonce = Guid.NewGuid().ToString("N");
        var folder = OwnedNativeRoot(nonce);
        using var dns = new UdpClient(new IPEndPoint(IPAddress.Loopback,0)); // local sink only; literal target needs no DNS
        var dnsEndpoint = $"127.0.0.1:{((IPEndPoint)dns.Client.LocalEndPoint!).Port}";
        using var relay = new TcpListener(IPAddress.Loopback,0);
        relay.Start();
        var relayPort = ((IPEndPoint)relay.LocalEndpoint).Port;
        var sentinels = new Dictionary<string,string> {
            [Authority(DocumentationV4)] = "weave-v4-" + nonce,
            [Authority(DocumentationV6)] = "weave-v6-" + nonce
        };
        var witness = RelayBothAsync(relay, sentinels, nonce, token);
        Exception? primary = null;
        bool baselineRead=false;uint? before4=null,before6=null;string? tunDevice=null;
        try
        {
            using var importer = new SubscriptionImporter();
            var record = importer.ImportText("dualstack", "inline://dualstack",
                $"proxies:\n- {{name: fixture-relay, type: http, server: 127.0.0.1, port: {relayPort}, username: fixture-user, password: fixture-pass}}\n");
            var bundle = new MihomoConfigBuilder().Build([record], [], record.Id, record.Nodes[0].Id,
                new WindowsNetworkOptions { EnableTun=true, Ipv6Enabled=true, RoutingMode=RoutingMode.Global }, folder);
            var v6 = RestrictFixtureConfig(bundle,dnsEndpoint,$"health-{nonce}.fixture.invalid");
            Assert.DoesNotContain(NetworkInterface.GetAllNetworkInterfaces(), a => a.Name.Equals(bundle.TunDevice,StringComparison.OrdinalIgnoreCase) &&
                a.OperationalStatus==OperationalStatus.Up);
            // Read-only selection before startup; no packet is sent.
            before4=BestInterface(DocumentationV4);before6=BestInterface(DocumentationV6);tunDevice=bundle.TunDevice;baselineRead=true;
            AdapterProof owned;
            await using (var process = new MihomoProcess(core))
            {
                Assert.True((await process.ValidateConfigAsync(bundle,token)).IsValid);
                await process.StartAsync(bundle,token);
                Assert.True(process.IsReady);
                owned=RequireTunAdapter(bundle,v6);
                RequireSelectedRoute(bundle,v6,owned,DocumentationV4);
                RequireSelectedRoute(bundle,v6,owned,DocumentationV6);
                foreach (var destination in new[] { DocumentationV4, DocumentationV6 })
                {
                    int connections=0;
                    using var handler=new SocketsHttpHandler {
                        UseProxy=false, AllowAutoRedirect=false, UseCookies=false,
                        ConnectTimeout=TimeSpan.FromSeconds(5),
                        // No interface bind; actual Windows unbound socket routing.
                        // Fail before attempting TCP if the exact docs target or
                        // selected interface changed. Verify kernel chosen local
                        // address/route before letting HttpClient send any HTTP.
                        ConnectCallback=async (ctx,ct)=>
                        {
                            var expectedHost=destination.ToString();
                            if(ctx.DnsEndPoint.Port!=TargetPort ||
                                (ctx.DnsEndPoint.Host!=expectedHost && ctx.DnsEndPoint.Host!=$"[{expectedHost}]"))
                                throw new InvalidDataException("Unexpected synthetic destination.");
                            RequireSelectedRoute(bundle,v6,owned,destination);
                            if(Interlocked.Increment(ref connections)!=1)throw new IOException("Unexpected additional fixture connection.");
                            var socket=new Socket(destination.AddressFamily,SocketType.Stream,ProtocolType.Tcp){NoDelay=true};
                            try
                            {
                                await socket.ConnectAsync(new IPEndPoint(destination,TargetPort),ct).ConfigureAwait(false);
                                var local=(IPEndPoint)socket.LocalEndPoint!;
                                var remote=(IPEndPoint)socket.RemoteEndPoint!;
                                if(local.AddressFamily!=destination.AddressFamily || !owned.LocalAddresses.Contains(local.Address) ||
                                    !remote.Address.Equals(destination) || remote.Port!=TargetPort)
                                    throw new IOException("Actual selected source/destination did not match the owned TUN.");
                                RequireSelectedRoute(bundle,v6,owned,destination);
                                return new NetworkStream(socket,ownsSocket:true);
                            }
                            catch { socket.Dispose(); throw; }
                        }
                    };
                    using var client=new HttpClient(handler){Timeout=Timeout.InfiniteTimeSpan};
                    var url=$"http://{Authority(destination)}/weave/{nonce}";
                    var body=await client.GetStringAsync(url,token);
                    Assert.Equal(sentinels[Authority(destination)],body);Assert.Equal(1,connections);
                    RequireSelectedRoute(bundle,v6,owned,destination);
                    output.WriteLine($"PINNED_LOCAL_TUN_FAMILY family={(destination.AddressFamily==AddressFamily.InterNetwork?"IPv4":"IPv6")} selectedOwnedInterface=true chosenOwnedAddress=true localRelayNonce=true");
                }
                Assert.Equal(2,await witness.WaitAsync(token));
                await process.StopAsync();
                Assert.False(process.IsRunning);
            }

        }
        catch(Exception e){primary=e;throw;}
        finally
        {
            try
            {
                deadline.Cancel();relay.Stop();
                // Preserve xUnit's normal await context. The witness must complete
                // successfully on a pass; only retain an already existing primary
                // error when shutdown makes the pending witness fault/cancel.
                try { await witness; }
                catch (Exception e) when (primary is not null) { output.WriteLine("Synthetic relay drain: " + e.GetType().Name); }
            }
            finally
            {
              try
              {
                // On both pass and failed startup/forwarding, the exact owned
                // MihomoProcess has been disposed. Check prior route selection
                // and previously absent active named TUN, without modifying a
                // route or stopping another process. Use independent deadline
                // so cancellation of the primary test does not skip cleanup.
                if(baselineRead)
                {
                    using var settle=new CancellationTokenSource(TimeSpan.FromSeconds(6));
                    while(NetworkInterface.GetAllNetworkInterfaces().Any(a=>a.Name.Equals(tunDevice,StringComparison.OrdinalIgnoreCase) &&
                            a.OperationalStatus==OperationalStatus.Up) ||
                        BestInterface(DocumentationV4)!=before4 || BestInterface(DocumentationV6)!=before6)
                        await Task.Delay(100,settle.Token);
                    output.WriteLine("PINNED_LOCAL_TUN_DUALSTACK_STOP priorBestInterfacesRestored=true namedActiveAdapterGone=true");
                }
            }
              catch(Exception e) when(primary is not null){output.WriteLine("Owned synthetic route restoration unconfirmed: "+e.GetType().Name);}
              finally
              {
                try { await NativeSessionCleanup.DeleteAsync(folder); }
                catch(Exception e) when(primary is not null){output.WriteLine("Owned synthetic session cleanup failed: "+e.GetType().Name);}
              }
            }
        }
    }

    private static async Task<int> RelayBothAsync(TcpListener listener, Dictionary<string,string> bodies, string nonce, CancellationToken token)
    {
        const string expectedAuth="Basic Zml4dHVyZS11c2VyOmZpeHR1cmUtcGFzcw==";
        var seen=new HashSet<string>(StringComparer.Ordinal);
        for(int attempt=0;attempt<32 && seen.Count<2;attempt++)
        {
            using var conn=await listener.AcceptTcpClientAsync(token);
            if(!IPAddress.IsLoopback(((IPEndPoint)conn.Client.RemoteEndPoint!).Address))
                throw new InvalidDataException("Non-loopback synthetic relay caller.");
            using var limit=CancellationTokenSource.CreateLinkedTokenSource(token);limit.CancelAfter(TimeSpan.FromSeconds(5));
            await using var stream=conn.GetStream();
            var header=await SyntheticUpstream.ReadHeaderAsync(stream,limit.Token,allowEmptyProbe:true);
            if(header.Length==0)continue;
            var lines=header.Split("\r\n",StringSplitOptions.None);
            var matches=bodies.Keys.Where(a=>lines[0]==$"CONNECT {a} HTTP/1.1" || lines[0]==$"CONNECT {a} HTTP/1.0").ToArray();
            var auth=lines.Skip(1).Where(l=>l.StartsWith("Proxy-Authorization:",StringComparison.OrdinalIgnoreCase))
                .Select(l=>l[(l.IndexOf(':')+1)..].Trim()).ToArray();
            if(matches.Length!=1 || auth.Length!=1 || auth[0]!=expectedAuth || !seen.Add(matches[0]))
                throw new InvalidDataException("Unexpected, duplicate or unauthenticated local relay CONNECT.");
            await stream.WriteAsync("HTTP/1.1 200 Connection established\r\n\r\n"u8.ToArray(),limit.Token);
            var request=await SyntheticUpstream.ReadHeaderAsync(stream,limit.Token);
            if(!request.StartsWith($"GET /weave/{nonce} HTTP/1.1\r\n",StringComparison.Ordinal))
                throw new InvalidDataException("Unexpected exact synthetic nonce request.");
            var body=bodies[matches[0]];
            await stream.WriteAsync(Encoding.ASCII.GetBytes($"HTTP/1.1 200 OK\r\nContent-Length: {body.Length}\r\nConnection: close\r\n\r\n{body}"),limit.Token);
        }
        if(seen.Count!=2)throw new InvalidDataException("Both actual family-specific local relay requests required.");
        return seen.Count;
    }
}
