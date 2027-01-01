using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32;
using Weave.Windows;
using Weave.Windows.Core;

// A deliberately closed fixture: one pinned public repository file and its actual signed stable feed.
// No arbitrary target, untrusted config, listener on LAN, private traffic, or
// user device. The captured receipt contains just phase success, bytes and relay counts.
internal static class PublicPathFixture
{
    private const string Host = "raw.githubusercontent.com";
    private const string Url = "https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/b3dc5e93f694aff3cc177eb4996358693fbc69e2/windows/README.md";
    private const string Expected = "825ff2557eacbcd605a695bc3d925bb9432d09f8a2b214fbe00d6879e49f6cff";
    private const string RelayFile = "Weave.PublicRelay.exe";
    // Exactly the product's default encrypted DNS destinations. The
    // disposable TLS relay never looks at decrypted DNS payloads or accepts
    // arbitrary destinations. DNS is distinct from the test content route.
    private static readonly string[] FixedDnsHosts = ["dns.alidns.com","doh.pub"];
    private static readonly string[] FixedDnsIps = ["223.5.5.5","1.1.1.1"];
    private sealed record RelayTarget(IPAddress Address,bool Data);
    internal static bool IsIsolated =>
        OperatingSystem.IsWindows() &&
        Environment.GetEnvironmentVariable("WEAVE_ISOLATED_SERVICE_TEST") == "1" &&
        Environment.GetEnvironmentVariable("GITHUB_ACTIONS") == "true" &&
        Regex.IsMatch(Environment.UserName, "^Weave[0-9a-f]{12}$", RegexOptions.CultureInvariant | RegexOptions.IgnoreCase) &&
        Regex.IsMatch(Path.GetFileName(AppContext.BaseDirectory.TrimEnd(Path.DirectorySeparatorChar)), "^Weave-CI-[0-9a-f]{12}$", RegexOptions.CultureInvariant | RegexOptions.IgnoreCase);

    internal static async Task<int> RelayMainAsync(string[] args)
    {
        if (!IsIsolated || args is not ["public-relay", var ipText, var mode] ||
            mode is not ("allow" or "reject") || !IPAddress.TryParse(ipText, out var address) ||
            address.AddressFamily != AddressFamily.InterNetwork || !PublicSubscriptionAddress.IsPublic(address))
            return 2;
        // Only the authorized parent's DNS-selected address for the fixed host.
        // Re-resolve before starting while no test tunnel exists; immutable
        // allowed IP prevents an upstream destination being chosen by a caller.
        var addresses = await Dns.GetHostAddressesAsync(Host).WaitAsync(TimeSpan.FromSeconds(5));
        var allowed = addresses.Where(ip => ip.AddressFamily == AddressFamily.InterNetwork && PublicSubscriptionAddress.IsPublic(ip)).ToArray();
        if (!allowed.Contains(address)) return 3;
        var targets=new Dictionary<string,RelayTarget>(StringComparer.OrdinalIgnoreCase);
        void Add(string authority, IPAddress ip, bool data)
        {
            if(!targets.TryAdd(authority+":443",new(ip,data))&&targets[authority+":443"].Data!=data)
                throw new IOException("Disjoint public fixture destinations collided.");
        }
        Add(Host,address,true);
        foreach(var ip in allowed)Add(ip.ToString(),address,true);
        foreach(var host in FixedDnsHosts)
        {
            try
            {
                var dns=(await Dns.GetHostAddressesAsync(host).WaitAsync(TimeSpan.FromSeconds(5))).Where(ip=>ip.AddressFamily==AddressFamily.InterNetwork&&PublicSubscriptionAddress.IsPublic(ip)).ToArray();
                if(dns.Length==0)continue;
                Add(host,dns[0],false);foreach(var ip in dns)Add(ip.ToString(),dns[0],false);
            }
            catch(Exception error) when (error is SocketException or TimeoutException) { /* unavailable fixed resolver remains refused, no arbitrary DNS fallback */ }
        }
        foreach(var literal in FixedDnsIps)
        {
            var ip=IPAddress.Parse(literal);
            if(!PublicSubscriptionAddress.IsPublic(ip))return 3;
            Add(literal,ip,false);
        }
        using var stop = new CancellationTokenSource();
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var tasks = new List<Task>();
        // Console.In.ReadLineAsync is synchronous for console input (even
        // redirected standard input). Starting it here used to print LISTEN,
        // then deadlock before the accept loop until the parent's stop line.
        // Start the real socket accept path, and isolate the blocking console
        // read on one dedicated thread for this disposable relay.
        async Task AcceptAsync()
        {
            try
            {
                while (true)
                {
                    TcpClient peer;
                    try { peer = await listener.AcceptTcpClientAsync(stop.Token); }
                    catch (SocketException error) when (error.SocketErrorCode == SocketError.ConnectionReset)
                    {
                        // A queued peer can reset before Windows completes Accept.
                        // Keep listening without counting it as an accepted request.
                        Console.WriteLine("PEER_RESET_BEFORE_ACCEPT");
                        if (stop.IsCancellationRequested) break;
                        continue;
                    }
                    Console.WriteLine("PEER_ACCEPTED");
                    tasks.RemoveAll(task => task.IsCompleted);
                    if (tasks.Count >= 8) { peer.Dispose(); continue; }
                    tasks.Add(HandleAsync(peer, targets, mode == "reject", stop.Token));
                }
            }
            catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
        }
        var acceptLoop = AcceptAsync(); // reaches its first real socket await before readiness
        var input = Task.Factory.StartNew(() => Console.ReadLine(), CancellationToken.None,
            TaskCreationOptions.LongRunning, TaskScheduler.Default);
        Console.WriteLine("LISTEN " + ((IPEndPoint)listener.LocalEndpoint).Port);
        Console.Out.Flush();
        await input;
        stop.Cancel();
        await acceptLoop;
        await Task.WhenAll(tasks);
        return 0;
    }

    private static async Task HandleAsync(TcpClient peer, IReadOnlyDictionary<string,RelayTarget> targets, bool reject, CancellationToken token)
    {
        using (peer)
        using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(token))
        {
            deadline.CancelAfter(TimeSpan.FromSeconds(20));
            try
            {
                using var wire = peer.GetStream();
                var header = new List<byte>(256);
                byte[] one = new byte[1];
                while (header.Count < 8192)
                {
                    if (await wire.ReadAsync(one, deadline.Token) != 1) return;
                    header.Add(one[0]);
                    int n = header.Count;
                    if (n >= 4 && header[n-4] == 13 && header[n-3] == 10 && header[n-2] == 13 && header[n-1] == 10) break;
                }
                if (header.Count >= 8192) return;
                var line = Encoding.ASCII.GetString(header.ToArray()).Split("\r\n", 2)[0].Split(' ', StringSplitOptions.RemoveEmptyEntries);
                if (line is not ["CONNECT", var authority, var version] || version is not ("HTTP/1.0" or "HTTP/1.1") ||
                    !targets.TryGetValue(authority,out var target))
                {
                    Console.WriteLine("REFUSED_OTHER");
                    return;
                }
                if (target.Data) Console.WriteLine("DATA_ATTEMPT");
                if (reject && target.Data)
                {
                    Console.WriteLine("REJECT");
                    await wire.WriteAsync("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"u8.ToArray(), deadline.Token);
                    return;
                }
                using var remote = new TcpClient(AddressFamily.InterNetwork);
                try { await remote.ConnectAsync(target.Address, 443, deadline.Token); }
                catch (Exception error) when (error is SocketException or OperationCanceledException)
                { Console.WriteLine(target.Data ? "DATA_UPSTREAM_FAILED" : "DNS_UPSTREAM_FAILED"); return; }
                using var outbound = remote.GetStream();
                await wire.WriteAsync("HTTP/1.1 200 Connection Established\r\n\r\n"u8.ToArray(), deadline.Token);
                Console.WriteLine(target.Data ? "FORWARD" : "DNS_FORWARD");
                var upload = wire.CopyToAsync(outbound, deadline.Token);
                var download = outbound.CopyToAsync(wire, deadline.Token);
                await Task.WhenAny(upload, download);
                deadline.Cancel();
                try { await Task.WhenAll(upload, download); }
                catch (Exception error) when (error is IOException or OperationCanceledException or SocketException) { }
            }
            catch (Exception error) when (error is IOException or OperationCanceledException or SocketException) { }
        }
    }

    private sealed class Relay : IAsyncDisposable
    {
        private readonly Process _process;
        private ChildProcessLifetime? _job;
        private Task? _reader;
        private int _forward, _reject, _other, _attempt, _dns, _upstreamFailed, _dnsFailed, _accepted;
        internal int Port { get; private set; }
        internal int Forwarded => Volatile.Read(ref _forward);
        internal int Rejected => Volatile.Read(ref _reject);
        internal int Other => Volatile.Read(ref _other);
        internal int Attempted => Volatile.Read(ref _attempt);
        internal int Accepted => Volatile.Read(ref _accepted);
        internal int DnsForwarded => Volatile.Read(ref _dns);
        internal int UpstreamFailed => Volatile.Read(ref _upstreamFailed);
        internal int DnsFailed => Volatile.Read(ref _dnsFailed);
        private Relay(Process process) => _process = process;

        internal static async Task<Relay> StartAsync(IPAddress address, bool reject, CancellationToken token)
        {
            var start = new ProcessStartInfo(Path.Combine(AppContext.BaseDirectory, RelayFile))
            { UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true, RedirectStandardOutput = true };
            start.ArgumentList.Add("public-relay"); start.ArgumentList.Add(address.ToString()); start.ArgumentList.Add(reject ? "reject" : "allow");
            var process = Process.Start(start) ?? throw new IOException("Public relay launch failed.");
            var relay = new Relay(process);
            try
            {
                relay._job = new ChildProcessLifetime(process);
                var line = await process.StandardOutput.ReadLineAsync(token);
                if (line is null || !line.StartsWith("LISTEN ", StringComparison.Ordinal) ||
                    !int.TryParse(line[7..], out int port) || port is < 1 or > 65535)
                    throw new IOException("Public relay did not provide its listener.");
                relay.Port = port;
                relay._reader = Task.Run(async () =>
                {
                    while (await process.StandardOutput.ReadLineAsync() is { } row)
                        switch (row)
                        {
                            case "PEER_ACCEPTED": Interlocked.Increment(ref relay._accepted); break;
                            case "FORWARD": Interlocked.Increment(ref relay._forward); break;
                            case "REJECT": Interlocked.Increment(ref relay._reject); break;
                            case "REFUSED_OTHER": Interlocked.Increment(ref relay._other); break;
                            case "DATA_ATTEMPT": Interlocked.Increment(ref relay._attempt); break;
                            case "DNS_FORWARD": Interlocked.Increment(ref relay._dns); break;
                            case "DATA_UPSTREAM_FAILED": Interlocked.Increment(ref relay._upstreamFailed); break;
                            case "DNS_UPSTREAM_FAILED": Interlocked.Increment(ref relay._dnsFailed); break;
                        }
                });
                return relay;
            }
            catch { await relay.DisposeAsync(); throw; }
        }

        internal async Task VerifyDeniedPeerAsync(CancellationToken token)
        {
            // Bounded loopback-only admission proof that the relay's accept
            // loop runs while the parent keeps stdin open. The fixed unknown
            // authority cannot be forwarded, not even resolved.
            var beforeAccepted=Accepted; var beforeOther=Other;
            using var deadline=CancellationTokenSource.CreateLinkedTokenSource(token);
            deadline.CancelAfter(TimeSpan.FromSeconds(5));
            using var peer=new TcpClient(AddressFamily.InterNetwork);
            await peer.ConnectAsync(IPAddress.Loopback,Port,deadline.Token);
            using var wire=peer.GetStream();
            await wire.WriteAsync("CONNECT fixture-denied.invalid:443 HTTP/1.1\r\nHost: fixture-denied.invalid:443\r\n\r\n"u8.ToArray(),deadline.Token);
            if(await wire.ReadAsync(new byte[1],deadline.Token)!=0)
                throw new IOException("Unknown relay authority unexpectedly produced a response.");
            while(Accepted==beforeAccepted||Other==beforeOther)
                await Task.Delay(20,deadline.Token);
            if(Attempted!=0||Forwarded!=0||Rejected!=0||DnsForwarded!=0)
                throw new IOException("Denied relay peer reached a forwarded path.");
        }

        public async ValueTask DisposeAsync()
        {
            try
            {
                if (!_process.HasExited)
                {
                    try { await _process.StandardInput.WriteLineAsync("stop"); } catch (IOException) { }
                    using var finish = new CancellationTokenSource(TimeSpan.FromSeconds(6));
                    try { await _process.WaitForExitAsync(finish.Token); }
                    catch (OperationCanceledException)
                    {
                        _process.Kill(entireProcessTree: true);
                        using var kill = new CancellationTokenSource(TimeSpan.FromSeconds(4));
                        await _process.WaitForExitAsync(kill.Token);
                        throw new IOException("Owned public relay did not retire normally.");
                    }
                }
                if (_reader is not null) await _reader;
                if (_process.ExitCode != 0) throw new IOException("Owned public relay failed.");
            }
            finally { _job?.Dispose(); _process.Dispose(); }
        }
    }

    // Probe content, not just HTTP status/curl exit. TLS stays platform-default.
    private static async Task<bool> FetchAsync(HttpClient client, CancellationToken token, string phase)
    {
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(token);
        budget.CancelAfter(TimeSpan.FromSeconds(15));
        try
        {
            using var response = await client.GetAsync(Url, HttpCompletionOption.ResponseHeadersRead, budget.Token);
            if (response.StatusCode != HttpStatusCode.OK) { Console.WriteLine($"PUBLIC_HTTP {phase} status={(int)response.StatusCode}"); return false; }
            using var data = await response.Content.ReadAsStreamAsync(budget.Token);
            using var body = new MemoryStream();
            var chunk = new byte[4096];
            while (true)
            {
                int count = await data.ReadAsync(chunk, budget.Token);
                if (count == 0) break;
                if (body.Length + count > 32768) { Console.WriteLine($"PUBLIC_HTTP {phase} body-too-large"); return false; }
                body.Write(chunk, 0, count);
            }
            bool match=Convert.ToHexString(SHA256.HashData(body.ToArray())).Equals(Expected,StringComparison.OrdinalIgnoreCase);
            Console.WriteLine($"PUBLIC_HTTP {phase} status=200 bytes={body.Length} hash={match}");
            return match;
        }
        catch (Exception error) when (error is IOException or HttpRequestException or OperationCanceledException)
        {
            token.ThrowIfCancellationRequested();
            var request=error as HttpRequestException;
            var cause=error.GetBaseException();
            Console.WriteLine($"PUBLIC_HTTP {phase} error={error.GetType().Name} detail={request?.HttpRequestError.ToString()??cause.GetType().Name} socket={(cause as SocketException)?.SocketErrorCode.ToString()??"none"}");
            return false;
        }
    }

    private static HttpClient Client(int? mixedPort) => new(new SocketsHttpHandler
    {
        UseProxy = mixedPort.HasValue,
        Proxy = mixedPort.HasValue ? new WebProxy("http://127.0.0.1:" + mixedPort.Value) : null,
        AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(6),
    }) { Timeout = Timeout.InfiniteTimeSpan };

    internal static async Task<int> SystemClientAsync(string[] args)
    {
        if (!IsIsolated || args is not ["public-system-client", var value] || !int.TryParse(value, out int port)) return 2;
        var uri = new Uri(Url);
        var system = HttpClient.DefaultProxy;
        if (system.IsBypassed(uri) || system.GetProxy(uri) is not { Host: "127.0.0.1" } proxy || proxy.Port != port) return 3;
        using var token = new CancellationTokenSource(TimeSpan.FromSeconds(25));
        using var client = new HttpClient(new SocketsHttpHandler { UseProxy = true, AllowAutoRedirect = false, UseCookies = false });
        Console.WriteLine("PUBLIC_OS_DEFAULT_PROXY_EXACT_ENDPOINT");
        return await FetchAsync(client, token.Token, "OS_DEFAULT_PROXY") ? 0 : 4;
    }

    private static async Task<bool> VerifySystemProxyAsync(int port, string folder, CancellationToken token, bool tun = false)
    {
        const string registry = @"Software\Microsoft\Windows\CurrentVersion\Internet Settings";
        using var key = Registry.CurrentUser.OpenSubKey(registry, writable: true) ?? throw new IOException("Missing disposable proxy settings.");
        var names = new[] { "ProxyEnable", "ProxyServer", "ProxyOverride", "AutoConfigURL" };
        object?[] Before() => names.Select(n => key.GetValue(n, null, RegistryValueOptions.DoNotExpandEnvironmentNames)).ToArray();
        RegistryValueKind?[] Kinds() => names.Select(n => key.GetValueNames().Contains(n) ? (RegistryValueKind?)key.GetValueKind(n) : null).ToArray();
        var previous = Before(); var kinds = Kinds();
        if (!string.IsNullOrWhiteSpace(previous[3] as string)) throw new IOException("Unexpected PAC in disposable user.");
        if (previous.Zip(kinds).Any(field => field.Second is not (null or RegistryValueKind.String or RegistryValueKind.DWord)))
            throw new IOException("Unexpected disposable prior proxy field type.");
        var product = new WindowsSystemProxy(folder);
        bool publicPassed=false;
        try
        {
            // Represent another local client's pre-existing manual proxy in the
            // new ordinary CI account; real user state is never read or modified.
            key.SetValue("ProxyEnable", 1, RegistryValueKind.DWord);
            key.SetValue("ProxyServer", "127.0.0.1:9", RegistryValueKind.String);
            key.SetValue("ProxyOverride", "<local>;localhost", RegistryValueKind.String);
            var priorManual = Before(); var manualKinds = Kinds();
            foreach (bool omittedTun in new[] { false, true })
            {
                new ConnectionCapture(omittedTun, false).ApplySystemProxy(port, product.Enable);
                if (!Before().SequenceEqual(priorManual) || !Kinds().SequenceEqual(manualKinds) ||
                    File.Exists(Path.Combine(folder, "system-proxy-backup.bin")))
                    throw new IOException("Non-acquiring capture changed actual prior Windows manual proxy.");
            }
            try
            {
                new ConnectionCapture(tun, true).ApplySystemProxy(port, product.Enable);
                var start = new ProcessStartInfo(Path.Combine(AppContext.BaseDirectory, "Weave.Windows.exe"))
                {
                    UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true,
                };
                start.ArgumentList.Add("public-system-client"); start.ArgumentList.Add(port.ToString(System.Globalization.CultureInfo.InvariantCulture));
                // Only this disposable child: no runner/user environment or system policy changes.
                foreach (var variable in new[] { "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY" }) start.Environment.Remove(variable);
                using var child = Process.Start(start) ?? throw new IOException("System-proxy consumer launch failed.");
                ChildProcessLifetime? job = null;
                try
                {
                    job = new ChildProcessLifetime(child);
                    using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
                    limit.CancelAfter(TimeSpan.FromSeconds(30));
                    var output=child.StandardOutput.ReadToEndAsync(limit.Token);
                    await child.WaitForExitAsync(limit.Token);
                    var childLines=(await output).Split('\n',StringSplitOptions.RemoveEmptyEntries|StringSplitOptions.TrimEntries);
                    // Only fixed, sanitized fixture evidence from this own child.
                    foreach(var line in childLines)
                        if(line.StartsWith("PUBLIC_",StringComparison.Ordinal))Console.WriteLine(line);
                    publicPassed=child.ExitCode==0&&childLines.Count(line=>line=="PUBLIC_OS_DEFAULT_PROXY_EXACT_ENDPOINT")==1;
                    Console.WriteLine($"PUBLIC_OS_PROXY_CHILD_EXIT {child.ExitCode}");
                }
                finally
                {
                    if (!child.HasExited)
                    {
                        child.Kill(entireProcessTree: true);
                        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(5));
                        await child.WaitForExitAsync(stop.Token);
                    }
                    job?.Dispose();
                }
            }
            finally
            {
                product.Recover();
                if (!Before().SequenceEqual(priorManual) || !Kinds().SequenceEqual(manualKinds) ||
                    File.Exists(Path.Combine(folder, "system-proxy-backup.bin")))
                    throw new IOException("Actual prior manual proxy values did not recover exactly.");
            }
            // An existing explicit PAC must be refused without overwriting it.
            key.SetValue("AutoConfigURL", "http://127.0.0.1:9/synthetic.pac", RegistryValueKind.String);
            var priorPac = Before(); var pacKinds = Kinds();
            foreach (bool omittedTun in new[] { false, true })
            {
                new ConnectionCapture(omittedTun, false).ApplySystemProxy(port, product.Enable);
                if (!Before().SequenceEqual(priorPac) || !Kinds().SequenceEqual(pacKinds) ||
                    File.Exists(Path.Combine(folder, "system-proxy-backup.bin")))
                    throw new IOException("Non-acquiring capture changed actual disposable Windows PAC.");
            }
            Console.WriteLine("PUBLIC_NONACQUIRING_CAPTURE_MANUAL_AND_PAC_UNCHANGED");
            bool refused = false;
            try { product.Enable(port); }
            catch (InvalidOperationException) { refused = true; }
            if (!refused || !Before().SequenceEqual(priorPac) || !Kinds().SequenceEqual(pacKinds))
                throw new IOException("Actual PAC conflict did not preserve prior settings.");
        }
        finally
        {
            for (int i = 0; i < names.Length; i++)
                if (previous[i] is { } value && kinds[i] is { } kind) key.SetValue(names[i], value, kind);
                else key.DeleteValue(names[i], throwOnMissingValue: false);
            if (!Before().SequenceEqual(previous) || !Kinds().SequenceEqual(kinds) || File.Exists(Path.Combine(folder, "system-proxy-backup.bin")))
                throw new IOException("Actual disposable original proxy values did not recover exactly.");
            if (!NotifyProxyChanged()) throw new IOException("Disposable original proxy refresh failed.");
        }
        Console.WriteLine("PUBLIC_SYSTEM_PROXY_PRODUCT_RESTORE_EXACT_AND_PAC_REFUSED " + (tun ? "TUN_AND_PROXY" : "PROXY_ONLY"));
        return publicPassed;
    }

    [System.Runtime.InteropServices.DllImport("wininet.dll", SetLastError = true)]
    private static extern bool InternetSetOption(IntPtr handle, int option, IntPtr buffer, int length);
    private static bool NotifyProxyChanged()
    {
        var changed = InternetSetOption(IntPtr.Zero, 39, IntPtr.Zero, 0);
        var refreshed = InternetSetOption(IntPtr.Zero, 37, IntPtr.Zero, 0);
        return changed && refreshed;
    }

    internal static async Task<int> RunAsync(string servicePath, string isolatedRoot)
    {
        if (!IsIsolated) return 2;
        // Use only the new directory owned/provisioned for this exact
        // disposable account; the administrator's inherited TEMP is not ours.
        var expectedRoot = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "Weave-CI-Public-" + Environment.UserName[5..]);
        if (!Path.GetFullPath(isolatedRoot).Equals(expectedRoot, StringComparison.OrdinalIgnoreCase) ||
            !Directory.Exists(expectedRoot) || (File.GetAttributes(expectedRoot) & FileAttributes.ReparsePoint) != 0)
            throw new IOException("Public fixture root did not match the disposable account.");
        using var identity = WindowsIdentity.GetCurrent();
        var owner = identity.User ?? throw new IOException("Missing ordinary-user SID.");
        var parentInfo = new DirectoryInfo(expectedRoot);
        var originalOwner = parentInfo.GetAccessControl(AccessControlSections.Owner).GetOwner(typeof(SecurityIdentifier));
        if (originalOwner == owner) throw new IOException("Fixture parent must remain administrator-owned.");
        bool deniedForeign = false;
        try { using var invalid = RuntimeSession.Reserve(expectedRoot); }
        catch (UnauthorizedAccessException) { deniedForeign = true; }
        if (!deniedForeign || !Equals(originalOwner, parentInfo.GetAccessControl(AccessControlSections.Owner).GetOwner(typeof(SecurityIdentifier))) ||
            Directory.EnumerateFiles(expectedRoot, "*.session").Any())
            throw new IOException("Runtime foreign owner was not safely refused.");
        Console.WriteLine("PUBLIC_FOREIGN_RUNTIME_ROOT_REFUSED_WITHOUT_MUTATION");
        var path = Path.Combine(expectedRoot, "run-" + Guid.NewGuid().ToString("N"));
        if (Directory.Exists(path)) throw new IOException("Public fixture run already exists.");
        var folder = Directory.CreateDirectory(path);
        Environment.SetEnvironmentVariable("TMP", folder.FullName, EnvironmentVariableTarget.Process);
        Environment.SetEnvironmentVariable("TEMP", folder.FullName, EnvironmentVariableTarget.Process);
        Console.WriteLine("PUBLIC_ORDINARY_USER_WORK_DIRECTORY_CONFIRMED");
        using var lifetime = new CancellationTokenSource(TimeSpan.FromMinutes(5));
        var token = lifetime.Token;
        // Public-only baseline before starting any packet interception.
        using (var direct = Client(null))
            if (!await FetchAsync(direct, token, "DIRECT_BASELINE")) throw new IOException("Public immutable baseline unavailable; not a client failure.");
        var addresses = await Dns.GetHostAddressesAsync(Host, token);
        var address = addresses.FirstOrDefault(ip => ip.AddressFamily == AddressFamily.InterNetwork && PublicSubscriptionAddress.IsPublic(ip))
            ?? throw new IOException("Public immutable host has no usable IPv4 address.");
        Console.WriteLine("PUBLIC_BASELINE_TLS_AND_SHA_OK");
        using var keyStream = typeof(PublicPathFixture).Assembly.GetManifestResourceStream("Weave.PublicProbe.UpdateKey")
            ?? throw new IOException("Exact enrolled public health proof asset missing.");
        var enrolledPublicKey = new byte[422];
        if (keyStream.Length != enrolledPublicKey.Length) throw new IOException("Unexpected enrolled public key length.");
        keyStream.ReadExactly(enrolledPublicKey);
        if (!Convert.ToHexString(SHA256.HashData(enrolledPublicKey)).Equals("2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873", StringComparison.OrdinalIgnoreCase))
            throw new IOException("Exact shipping public key required, no new identity.");
        var finished = false;
        try
        {
            {
                await using var a = await Relay.StartAsync(address, false, token);
                await using var b = await Relay.StartAsync(address, false, token);
                await using var reject = await Relay.StartAsync(address, true, token);
                await a.VerifyDeniedPeerAsync(token);
                await b.VerifyDeniedPeerAsync(token);
                await reject.VerifyDeniedPeerAsync(token);
                Console.WriteLine("PUBLIC_THREE_RELAY_LIVE_DENIAL_CONTROLS_CONFIRMED");
                Console.WriteLine("PUBLIC_THREE_OWNED_RELAYS_READY");
                var failures=new List<string>();
                // Independent actual TLS over the fixture itself before
                // attributing any subsequent result to the product.
                foreach(var entry in new[]{(Name:"A",Relay:a,Accept:true),(Name:"B",Relay:b,Accept:true),(Name:"REJECT",Relay:reject,Accept:false)})
                {
                    int before=entry.Relay.Attempted,forward=entry.Relay.Forwarded,denied=entry.Relay.Rejected;
                    using var relayHttp=Client(entry.Relay.Port);
                    var result=await FetchAsync(relayHttp,token,"DIRECT_RELAY_"+entry.Name);
                    for(int i=0;i<20&&(entry.Relay.Attempted==before||(entry.Accept?entry.Relay.Forwarded==forward:entry.Relay.Rejected==denied));i++)await Task.Delay(100,token);
                    bool match=result==entry.Accept&&entry.Relay.Attempted>before&&
                        (entry.Accept?entry.Relay.Forwarded>forward&&entry.Relay.Rejected==denied:entry.Relay.Rejected>denied&&entry.Relay.Forwarded==forward);
                    Console.WriteLine($"PUBLIC_INDEPENDENT_RELAY {entry.Name} confirmed={match}");
                    if(!match)failures.Add("fixture-relay-"+entry.Name);
                }
                var localRoot = Path.Combine(folder.FullName, "local-sessions");
                // Real ordinary-user existing directory inherits Modify only;
                // the previous redundant owner rewrite failed here.
                var localInfo = Directory.CreateDirectory(localRoot);
                if (!Equals(localInfo.GetAccessControl(AccessControlSections.Owner).GetOwner(typeof(SecurityIdentifier)), owner))
                    throw new IOException("Disposable local runtime was not created by current user.");
                using (var privateRootProof = RuntimeSession.Reserve(localRoot))
                {
                    var acl = localInfo.GetAccessControl(AccessControlSections.Owner | AccessControlSections.Access);
                    var rules = acl.GetAccessRules(true,true,typeof(SecurityIdentifier)).Cast<FileSystemAccessRule>().ToArray();
                    if (!acl.AreAccessRulesProtected || !Equals(acl.GetOwner(typeof(SecurityIdentifier)),owner) ||
                        rules is not [var sole] || sole.IdentityReference != owner || sole.IsInherited ||
                        sole.AccessControlType != AccessControlType.Allow || sole.FileSystemRights != FileSystemRights.FullControl ||
                        !await privateRootProof.CleanupAfterCoreExitAsync())
                        throw new IOException("Ordinary existing root privacy/retirement was not proven.");
                }
                Console.WriteLine("PUBLIC_ORDINARY_OWNED_RUNTIME_ACL_AND_RETIREMENT_CONFIRMED");
                using var importer = new SubscriptionImporter();
                var profile = importer.ImportText("Public test", "inline://public-proof",
                    $"proxies:\n- {{name: A, type: http, server: 127.0.0.1, port: {a.Port}}}\n" +
                    $"- {{name: B, type: http, server: 127.0.0.1, port: {b.Port}}}\n" +
                    $"- {{name: reject, type: http, server: 127.0.0.1, port: {reject.Port}}}\n");
                var relayRoute = new WindowsAppRoute { ProcessName = RelayFile, DisplayName = "Owned relay", Target = RouteTarget.Direct() };
                foreach (bool tun in new[] { false, true })
                foreach (var choice in new (string Name, bool Good)[] { ("A", true), ("REJECT", false), ("B", true), ("RECOVER_A", true) })
                {
                    // Imported order A,B,reject; use named nodes, never infer port from display order.
                    var selected = choice.Name == "REJECT" ? "reject" : choice.Name == "B" ? "B" : "A";
                    var node = profile.Nodes.Single(n => n.RawName == selected);
                    var options = new WindowsNetworkOptions { RoutingMode = RoutingMode.Rule, EnableTun = tun, Ipv6Enabled = false, ChinaDirect = false };
                    var beforeA = a.Forwarded; var beforeB = b.Forwarded; var beforeRejected = reject.Rejected;
                    var phase=(tun?"TUN":"PROXY")+"_"+choice.Name;
                    bool result;
                    bool? systemPassed=null;
                    (int A, int B, int R) dataDeltas = default;
                    // Record the previous eight data-path proofs BEFORE adding
                    // any health request; keep the exact relay oracle distinct.
                    async Task CaptureDataAndHealthAsync(int port)
                    {
                        for (int i = 0; i < 20 && a.Forwarded == beforeA && b.Forwarded == beforeB && reject.Rejected == beforeRejected; i++)
                            await Task.Delay(100, token);
                        // The stdout reader is asynchronous; let the already
                        // completed data proof drain before measuring the new
                        // independent health request's counters.
                        for (int i=0;i<20;i++)
                        {
                            var last=(a.Forwarded,b.Forwarded,reject.Rejected);
                            await Task.Delay(50,token);
                            if(last==(a.Forwarded,b.Forwarded,reject.Rejected))break;
                        }
                        dataDeltas=(a.Forwarded-beforeA,b.Forwarded-beforeB,reject.Rejected-beforeRejected);
                        if (choice.Name == "B") return;
                        var ha=a.Forwarded;var hb=b.Forwarded;var hr=reject.Rejected;
                        var endpoint = new ConnectionEndpoint(port,tun,new Dictionary<string,int>(StringComparer.Ordinal));
                        var clock=Stopwatch.StartNew();
                        var state=await ConnectionHealth.CheckAsync(endpoint,token,enrolledPublicKey);
                        // A valid signed public feed is the only admitted 200:
                        // the relay refuses the Google and YouTube authorities.
                        for(int i=0;i<20&&a.Forwarded==ha&&b.Forwarded==hb&&reject.Rejected==hr;i++)await Task.Delay(50,token);
                        int healthA=a.Forwarded-ha, healthB=b.Forwarded-hb, healthReject=reject.Rejected-hr;
                        var expected=choice.Good?ConnectionHealthState.Reachable:ConnectionHealthState.ProxyUnconfirmed;
                        var exact=state==expected&&(choice.Good?healthA>=(tun?2:1)&&healthB==0&&healthReject==0:healthA==0&&healthB==0&&healthReject>0);
                        Console.WriteLine($"PUBLIC_HEALTH_SIGNED_FALLBACK {phase} state={state} expected={expected} A={healthA} B={healthB} reject={healthReject} ms={clock.ElapsedMilliseconds} exact={exact}");
                        if(!exact)failures.Add(phase+"-signed-health");
                    }
                    if (tun)
                    {
                        await using var client = await BrokerClient.ConnectAsync(servicePath, token);
                        var broker = BrokerProfile.FromLocal([profile], [relayRoute], profile.Id, node.Id, options);
                        var runtime = await client.StartAsync(broker, token);
                        Console.WriteLine("PUBLIC_TUN_CORE_READY " + choice.Name);
                        using var http = Client(null); // actual Windows route, not explicit proxy
                        result = await FetchAsync(http, token,phase);
                        if (choice.Name == "A")
                            systemPassed=await VerifySystemProxyAsync(runtime.MixedPort, folder.FullName, token, tun: true);
                        await CaptureDataAndHealthAsync(runtime.MixedPort);
                        await client.StopAsync(token);
                        if (client.IsReady) throw new IOException("Owned broker did not retire.");
                    }
                    else
                    {
                        using var session = RuntimeSession.Reserve(localRoot);
                        var bundle = new MihomoConfigBuilder().Build([profile], [relayRoute], profile.Id, node.Id, options, session.DirectoryPath);
                        await using(var process = new MihomoProcess(Path.Combine(AppContext.BaseDirectory, "runtime", "mihomo.exe")))
                        {
                            var valid = await process.ValidateConfigAsync(bundle, token);
                            if (!valid.IsValid) throw new IOException("Public fixture configuration rejected.");
                            await process.StartAsync(bundle, token);
                            Console.WriteLine("PUBLIC_LOCAL_CORE_READY " + choice.Name);
                            using var http = Client(bundle.MixedPort);
                            result = await FetchAsync(http, token,phase);
                            if (choice.Name == "A") systemPassed=await VerifySystemProxyAsync(bundle.MixedPort, folder.FullName, token);
                            await CaptureDataAndHealthAsync(bundle.MixedPort);
                            await process.StopAsync(token);
                            if (process.IsRunning) throw new IOException("Owned proxy core did not retire.");
                        }
                        if (!await session.CleanupAfterCoreExitAsync()) throw new IOException("Owned temporary config could not be safely retired.");
                    }
                    // Wait for the independently observed relay event. The wrong
                    // relay must not satisfy the chosen exit, even on HTTP failure.
                    int da = dataDeltas.A, db = dataDeltas.B, dr = dataDeltas.R;
                    Console.WriteLine($"PUBLIC_{(tun ? "TUN" : "PROXY")} {choice.Name} hash={result} relayA={da} relayB={db} reject={dr}");
                    bool correct = choice.Name switch
                    {
                        "REJECT" => !result && da == 0 && db == 0 && dr > 0,
                        "B" => result && da == 0 && db > 0 && dr == 0,
                        _ => result && da > 0 && db == 0 && dr == 0
                    };
                    Console.WriteLine($"PUBLIC_RELAY_PROGRESS {phase} A.attempt={a.Attempted} B.attempt={b.Attempted} reject.attempt={reject.Attempted} dns={a.DnsForwarded+b.DnsForwarded+reject.DnsForwarded} denied-other={a.Other+b.Other+reject.Other} data-upstream-failed={a.UpstreamFailed+b.UpstreamFailed+reject.UpstreamFailed} dns-failed={a.DnsFailed+b.DnsFailed+reject.DnsFailed}");
                    if (!correct || result != choice.Good) failures.Add(phase);
                    if (systemPassed is false) failures.Add(phase+"-system-proxy");
                    // Continue independent path observations only after the
                    // prior exact core and proxy settings actually retired.
                }
                if(failures.Count>0)
                {
                    Console.WriteLine("PUBLIC_MATRIX_INCOMPLETE "+string.Join(",",failures));
                    throw new IOException("Public path matrix contains failed observations.");
                }
            }
            // All three independent relay processes retired before this marker.
            finished = true;
        }
        finally
        {
            if (finished) folder.Delete(recursive: true);
            else Console.WriteLine("PUBLIC_FIXTURE_FAILURE_RETAINED_ON_DISPOSABLE_RUNNER");
        }
        Console.WriteLine("PUBLIC_DUAL_EXIT_NORMAL_REJECT_RECOVER_ALL_CONFIRMED");
        return 0;
    }
}
