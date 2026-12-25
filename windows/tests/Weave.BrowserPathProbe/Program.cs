using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using Weave.Windows.Core;

if (args.Length != 2 || !OperatingSystem.IsWindows())
{
    Console.Error.WriteLine("Windows only. Supply the pinned Mihomo executable and a new, empty receipt directory.");
    return 2;
}

const string pin = "CF894375DBC00AB6708C1314AC35BBD29059F4C37F315353AACA7F1A9C566DE6";
var core = Path.GetFullPath(args[0]);
var reportDir = Path.GetFullPath(args[1]);
if (!File.Exists(core) || !string.Equals(Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(core))), pin, StringComparison.Ordinal))
{
    Console.Error.WriteLine("Missing or mismatched pinned Mihomo. Nothing was started.");
    return 2;
}
var chrome = new[] { Environment.SpecialFolder.ProgramFiles, Environment.SpecialFolder.ProgramFilesX86 }
    .Select(x => Path.Combine(Environment.GetFolderPath(x), "Google", "Chrome", "Application", "chrome.exe")).FirstOrDefault(File.Exists);
if (chrome is null || Directory.Exists(reportDir) || File.Exists(reportDir))
{
    Console.Error.WriteLine("A machine installation of Chrome and a new receipt directory are required.");
    return 2;
}

Directory.CreateDirectory(reportDir);
var fixture = Directory.CreateTempSubdirectory("Weave-BrowserPath-");
var phases = new List<BrowserPhase>();
string? failure = null;
var clean = false;
var overlapChecks = 0;
using var lifetime = new CancellationTokenSource(TimeSpan.FromMinutes(3));
try
{
    foreach (bool oldRejected in new[] { false, true })
    {
        await LoopbackPath.VerifyLatePeerAsync(oldRejected, lifetime.Token);
        ++overlapChecks;
    }
    foreach (var address in new[] { IPAddress.Loopback, IPAddress.IPv6Loopback })
    {
        var family = address.Equals(IPAddress.Loopback) ? "IPv4" : "IPv6";
        await using var path = new LoopbackPath(address);
        using var importer = new SubscriptionImporter();
        var sub = importer.ImportText("Fixture", "inline://fixture",
            $"proxies:\n- {{name: Loopback, type: http, server: 127.0.0.1, port: {path.ProxyPort}}}\n");
        var folder = Path.Combine(fixture.FullName, family + "-core");
        var bundle = new MihomoConfigBuilder().Build([sub], [], sub.Id, sub.Nodes[0].Id,
            new() { RoutingMode = RoutingMode.Global, EnableTun = false, Ipv6Enabled = true }, folder);
        // Exercise the product's fixed-node/provider path; prohibit nonfixture online lookups and destinations.
        string yaml = File.ReadAllText(bundle.ConfigPath).Replace("\r\n", "\n", StringComparison.Ordinal);
        if (!yaml.Contains("  - MATCH,DEFAULT\n", StringComparison.Ordinal) || !yaml.Contains("dns:\n  enable: true\n", StringComparison.Ordinal))
            throw new InvalidDataException("Fixture no longer recognizes generated routing and DNS settings.");
        yaml = yaml.Replace("  - MATCH,DEFAULT\n", "  - IP-CIDR,127.0.0.1/32,DEFAULT,no-resolve\n  - IP-CIDR6,::1/128,DEFAULT,no-resolve\n  - MATCH,REJECT\n", StringComparison.Ordinal)
            .Replace("https://www.gstatic.com/generate_204", "http://127.0.0.1:9/generate_204", StringComparison.Ordinal)
            .Replace("dns:\n  enable: true\n", "dns:\n  enable: false\n", StringComparison.Ordinal);
        File.WriteAllText(bundle.ConfigPath, yaml);
        await using var running = new MihomoProcess(core);
        await running.StartAsync(bundle, lifetime.Token);
        foreach (var kind in new[] { "healthy", "reject", "recover" })
        {
            string nonce = Guid.NewGuid().ToString("N");
            var activePhase = path.Begin(nonce, reject: kind == "reject");
            string profile = Path.Combine(fixture.FullName, family + "-" + kind);
            var rendered = await IsolatedChrome.RenderAsync(chrome, bundle.MixedPort, path.ProbeUrl(nonce), profile, nonce, lifetime.Token);
            var counts = activePhase.Counts;
            var phase = new BrowserPhase(family, kind, rendered.Exit, rendered.Nonce, counts.Forwarded, counts.Rejected, counts.Served);
            phases.Add(phase);
            Console.WriteLine($"{family} {kind}: DOM nonce={phase.RenderedNonce}, relay pages={phase.ExactRequestsForwarded}, refused nonce requests={phase.ExactRequestsRejected}, origin pages={phase.ExactPagesServed}.");
            bool good = kind == "reject"
                ? !rendered.Nonce && counts.Rejected > 0 && counts.Forwarded == 0 && counts.Served == 0
                : rendered.Exit == 0 && rendered.Nonce && counts.Forwarded > 0 && counts.Served > 0;
            if (!good) throw new InvalidDataException($"{family}/{kind}: browser, relay and origin did not agree.");
        }
    }
}
catch (Exception e)
{
    // Do not attach raw HTML, browser diagnostics, paths or the core configuration.
    failure = e.GetType().Name;
    Console.Error.WriteLine($"Probe incomplete ({failure}); a process exit code alone is not a pass.");
}
finally
{
    clean = IsolatedChrome.TryRemoveOwnedFixture(fixture);
    if (!clean) Console.Error.WriteLine("The owned test directory could not be safely removed: " + fixture.FullName);
    var result = new { CoreSha256 = pin.ToLowerInvariant(), BrowserVersion = FileVersionInfo.GetVersionInfo(chrome).FileVersion,
        Scope = "Chrome HTTP through a per-process proxy and independent loopback origins, not OS proxy inheritance, public egress, DNS, TLS, or TUN",
        Passed = failure is null && phases.Count == 6 && overlapChecks == 2 && clean, NetworkChecksPassed = failure is null && phases.Count == 6,
        OverlapChecksPassed = overlapChecks, Failure = failure, FixtureRemoved = clean, Phases = phases };
    File.WriteAllText(Path.Combine(reportDir, "browser-path.json"), JsonSerializer.Serialize(result, new JsonSerializerOptions { WriteIndented = true }));
}
return failure is null && phases.Count == 6 && overlapChecks == 2 && clean ? 0 : 1;

internal sealed record BrowserPhase(string Family, string Phase, int BrowserExit, bool RenderedNonce,
    int ExactRequestsForwarded, int ExactRequestsRejected, int ExactPagesServed);
