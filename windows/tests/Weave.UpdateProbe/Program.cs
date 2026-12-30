using System.Net;
using System.Security.Cryptography;
using System.Text;
using Weave.Windows.Core;

if (args is ["--stage-public-stable-051", var frozenFeed, var destination, var deployedPublicKey])
{
    byte[] feed = await File.ReadAllBytesAsync(frozenFeed);
    byte[] deployedKeyBytes = await File.ReadAllBytesAsync(deployedPublicKey);
    if (Convert.ToHexStringLower(SHA256.HashData(feed)) != "10084b7438b686efc11684e8719e0f66681ddbef2bf6ac53815b7d577d58114f" ||
        Convert.ToHexStringLower(SHA256.HashData(deployedKeyBytes)) != "2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873")
        throw new CryptographicException("The public 0.5.1 fixture feed or deployed key changed.");
    var old = WindowsUpdate.Read(feed, deployedKeyBytes);
    if (old.Version != new Version(0, 5, 1) || old.Size != 105592976 ||
        Path.GetFileName(destination) != "Weave-Windows-0.5.1-x64-Setup.exe")
        throw new InvalidDataException("Expected the exact public Windows stable fixture.");
    using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(120));
    using var http = WindowsUpdate.CreateHttpClient();
    await old.StageAsync(http, destination, deadline.Token);
    await using var hold = await old.AcquireVerifiedAsync(destination, deadline.Token);
    Console.WriteLine($"Public old-only fixture verified: stable {old.Version}, {hold.Length} bytes.");
    return;
}

if (args.Length > 0)
{
    if (args is not ["--verify", var feedPath, var installerPath, var pubPath]) throw new ArgumentException("Expected --verify <feed> <installer> <public-key-der>");
    var release = WindowsUpdate.Read(await File.ReadAllBytesAsync(feedPath), await File.ReadAllBytesAsync(pubPath));
    if (Path.GetFileName(installerPath) != Path.GetFileName(release.PackageUri.AbsolutePath)) throw new InvalidDataException("Wrong installer basename");
    await using var verified = await release.AcquireVerifiedAsync(installerPath,default);
    Console.WriteLine($"Verified Windows x64 stable {release.Version}, {verified.Length} bytes.");
    return;
}
using var rsa = RSA.Create(2048);
using var wrong = RSA.Create(2048);
byte[] key = rsa.ExportSubjectPublicKeyInfo(), content = "fixture, not executable"u8.ToArray();
var body = $"WEAVE-WINDOWS-UPDATE/1\nstable\nwin-x64\n0.5.2\n{content.Length}\n{Convert.ToHexStringLower(SHA256.HashData(content))}\n";
byte[] Sign(string payload) => Encoding.ASCII.GetBytes(payload + Convert.ToBase64String(rsa.SignData(Encoding.ASCII.GetBytes(payload),HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1))+"\n");
void Require(bool b,string s) { if (!b) throw new Exception(s); }
async Task Reject(Func<Task> f, string name)
{
    try { await f(); } catch (Exception e) when (e is InvalidDataException or CryptographicException or HttpRequestException or IOException or OperationCanceledException) { return; }
    throw new Exception("unexpected acceptance: " + name);
}
WindowsUpdate Parse(byte[] input,byte[]? trust = null) => WindowsUpdate.Read(input,trust ?? key);
var wire = Sign(body);
var update = Parse(wire);
Require(update.PackageUri.ToString()=="https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v0.5.2/Weave-Windows-0.5.2-x64-Setup.exe","URL");
Require(update.IsNewerThan(new(0,5,1,9)) && !update.IsNewerThan(new(0,5,2)) && !update.IsNewerThan(new(0,5,3)), "monotonic version");
foreach(var (a,b) in new[]{("win-x64","android"),("stable","preview"),("0.5.2","00.5.2"),("0.5.2","0.5.2-rc1"),("0.5.2","0.5.2.1"),("0.5.2","../0.5.2"),("0.5.2","65535.1.1"),(content.Length.ToString(),"0"), (content.Length.ToString(),"999999999"),("\n","\r\n"),("stable","stable\nhttps://example.invalid"),("WEAVE-WINDOWS-UPDATE/1","WEAVE-WINDOWS-UPDATE/2")})
    await Reject(()=>Task.FromResult(Parse(Sign(body.Replace(a,b)))), "signed invalid fields: "+b);
await Reject(()=>Task.FromResult(Parse(wire,wrong.ExportSubjectPublicKeyInfo())),"wrong issuer");
await Reject(()=>Task.FromResult(Parse(wire,key.Concat(new byte[]{0}).ToArray())),"appended key");
using(var weak=RSA.Create(1024)) await Reject(()=>Task.FromResult(Parse(wire,weak.ExportSubjectPublicKeyInfo())),"short key");
await Reject(()=>Task.FromResult(Parse(Encoding.ASCII.GetBytes(Encoding.ASCII.GetString(wire).Replace("0.5.2","0.5.3")))),"altered version");
await Reject(()=>Task.FromResult(Parse(wire[..^5])),"truncation");
await Reject(()=>Task.FromResult(Parse(new byte[4100])),"oversized envelope");
var dir=Directory.CreateTempSubdirectory("weave-update-test-");
try
{
    // The normal local path is usable with the same component handles held by the GUI.
    var cache = Path.Combine(dir.FullName,"cache","job");
    using (UpdateFiles.PinDirectories(cache,true))
    {
        using var staged = new HttpClient(new Fixture(content));
        var stagedPath = Path.Combine(cache,"installer.exe");
        await update.StageAsync(staged,stagedPath,default);
        await using var readLease = await update.AcquireVerifiedAsync(stagedPath,default);
        Require(readLease.Length == content.Length,"component pins and installer read lease compose");
    }
    string settings = Path.Combine(dir.FullName,"update-preference");
    var time = new ProbeClock();
    var preferences = new WindowsUpdatePreference(settings,time);
    Require(preferences.Enabled && preferences.CanProbeAutomatically,"absent settings defaults to enabled");
    Require(preferences.ReserveProbe(manual:false),"first automatic probe is reserved");
    Require(!preferences.CanProbeAutomatically,"activation cannot duplicate prior probe");
    Require(!new WindowsUpdatePreference(settings,time).CanProbeAutomatically,"restart cannot duplicate prior probe");
    time.Now = TimeSpan.FromHours(12).Ticks - 1;
    Require(!preferences.CanProbeAutomatically,"interval before boundary");
    Require(!new WindowsUpdatePreference(settings,time).CanProbeAutomatically,"persisted interval before boundary");
    time.Now++;
    Require(preferences.CanProbeAutomatically,"restoration enabled exactly when due");
    Require(new WindowsUpdatePreference(settings,time).CanProbeAutomatically,"persisted interval expires at boundary");
    preferences.SetEnabled(false);
    Require(!preferences.CanProbeAutomatically && !new WindowsUpdatePreference(settings,time).Enabled,"opt-out survives restart");
    Require(preferences.ReserveProbe(manual:true),"manual check works with automatic checks disabled");
    preferences.SetEnabled(true);
    var relaunched = new WindowsUpdatePreference(settings,time);
    Require(relaunched.Enabled && !relaunched.CanProbeAutomatically,"opt-in survives restart with manual check cooldown");
    time.WallOffset = -TimeSpan.FromDays(1).Ticks;
    Require(!preferences.CanProbeAutomatically,"in-process cooldown uses the monotonic clock");
    var correctedClock = new WindowsUpdatePreference(settings,time);
    Require(!correctedClock.ReserveProbe(manual:false),"backwards clock change resets cooldown without a request");
    Require(!new WindowsUpdatePreference(settings,time).CanProbeAutomatically,"corrected timestamp survives restart");

    var stamp = settings + ".last-probe";
    File.WriteAllText(stamp,"corrupt");
    var damaged = new WindowsUpdatePreference(settings,time);
    Require(!damaged.ReserveProbe(manual:false),"invalid timestamp does not allow a background request");
    Require(damaged.ReserveProbe(manual:true),"manual check repairs the timestamp");
    Require(!new WindowsUpdatePreference(settings,time).CanProbeAutomatically,"repaired timestamp prevents duplicate check");

    var blockedSettings = Path.Combine(dir.FullName,"unwritable-probe");
    var blocked = new WindowsUpdatePreference(blockedSettings,time);
    Directory.CreateDirectory(blockedSettings + ".last-probe");
    Require(!blocked.ReserveProbe(manual:false),"failed durable write does not allow a background request");
    Require(blocked.ReserveProbe(manual:true),"manual check works even when saving its timestamp fails");
    File.WriteAllText(settings,"unexpected");
    Require(!new WindowsUpdatePreference(settings,time).Enabled,"invalid setting does not enable network");
    var progress = new InlineProgress();
    var media = new byte[190_000];
    var largerBody = $"WEAVE-WINDOWS-UPDATE/1\nstable\nwin-x64\n0.5.2\n{media.Length}\n{Convert.ToHexStringLower(SHA256.HashData(media))}\n";
    using (var bigger = new HttpClient(new Fixture(media,true)))
        await Parse(Sign(largerBody)).StageAsync(bigger,Path.Combine(dir.FullName,"large-download.exe"),default,progress);
    Require(progress.Values.Count > 1 && progress.Values[^1] == 100 &&
        progress.Values.SequenceEqual(progress.Values.Distinct().Order()),"progress bounded, increasing and complete");
    using (var midTransfer = new CancellationTokenSource())
    using (var transferClient = new HttpClient(new Fixture(media,true)))
    {
        var cancelProgress = new InlineProgress { CancelOnReport = midTransfer };
        await Reject(()=>Parse(Sign(largerBody)).StageAsync(transferClient,Path.Combine(dir.FullName,"partial.exe"),midTransfer.Token,cancelProgress),"cancel during data write");
        Require(cancelProgress.Values[0] is > 0 and < 100 && cancelProgress.Values.Count == 1,"no progress after cancel");
    }
    using var ok = new HttpClient(new Fixture(content));
    string path = Path.Combine(dir.FullName,"installer.exe");
    await update.StageAsync(ok,path,default);
    await using (var held = await update.AcquireVerifiedAsync(path,default))
    {
        Require(held.Length == content.Length,"accepted length");
        if (OperatingSystem.IsWindows()) await Reject(()=>Task.FromResult(File.OpenWrite(path)),"write exclusion");
    }
    await Reject(()=>update.StageAsync(ok,path,default), "no overwrite existing staged path");
    await File.WriteAllBytesAsync(path,new byte[content.Length]);
    await Reject(()=>update.AcquireVerifiedAsync(path,default),"changed bytes at launch");
    await File.WriteAllBytesAsync(path,[]);
    await Reject(()=>update.AcquireVerifiedAsync(path,default),"truncated staged file");
    foreach(int length in new[]{content.Length+1, content.Length-1})
    {
        using var invalid = new HttpClient(new Fixture(new byte[length],unknownLength:true));
        await Reject(()=>update.StageAsync(invalid,Path.Combine(dir.FullName,"file-"+length),default),"unknown-length streamed body mismatch");
    }
    using var announcedBad = new HttpClient(new Fixture([1,2]));
    string invalidPath = Path.Combine(dir.FullName,"too-short.exe");
    await Reject(()=>update.StageAsync(announcedBad,invalidPath,default),"announced size mismatch");
    Require(!File.Exists(invalidPath),"announced mismatch leaves no staged file");
    using (var trusted = new HttpClient(new Redirects(["https://release-assets.githubusercontent.com/example"],content)))
        await update.StageAsync(trusted,Path.Combine(dir.FullName,"github-cdn.exe"),default);
    foreach (string endpoint in new[]{
        "http://release-assets.githubusercontent.com/example","https://example.invalid/",
        "https://release-assets.githubusercontent.com.example.invalid/","https://release-assets.githubusercontent.com:9443/",
        "https://account@release-assets.githubusercontent.com/","https://github.com/wrong/repository"
    })
    {
        var redirect = new Redirects([endpoint],content);
        using var client = new HttpClient(redirect);
        await Reject(()=>update.StageAsync(client,Path.Combine(dir.FullName,"blocked-cdn.exe"),default),"disallowed redirect");
        Require(redirect.Calls == 1,"never request disallowed destination");
    }
    var fed = new Redirects(["https://release-assets.githubusercontent.com/example"],wire);
    using (var blockedFeed = new HttpClient(fed))
        await Reject(()=>WindowsUpdate.ReadFeedAsync(blockedFeed,default),"feed restricted to fixed URL");
    Require(fed.Calls == 1,"feed redirect target was not contacted");
    var loop = new Redirects(Enumerable.Repeat("https://release-assets.githubusercontent.com/example",5).ToArray(),content);
    using(var looping = new HttpClient(loop))
        await Reject(()=>update.StageAsync(looping,Path.Combine(dir.FullName,"loop.exe"),default),"bounded redirect loop");
    Require(loop.Calls == 4,"at most three redirect hops");
    using (var earlyStop = new CancellationTokenSource())
    {
        earlyStop.Cancel();
        using var canceledPackage = new HttpClient(new Fixture(content));
        var candidate = Path.Combine(dir.FullName,"canceled-package.exe");
        await Reject(()=>update.StageAsync(canceledPackage,candidate,earlyStop.Token),"canceled package");
        Require(!File.Exists(candidate),"cancel before transfer creates no file");
    }
    using var feed = new HttpClient(new Fixture(wire));
    Require((await WindowsUpdate.ReadFeedAsync(feed,default)).SequenceEqual(wire),"feed round trip");
    using var huge = new HttpClient(new Fixture(new byte[4097],true));
    await Reject(()=>WindowsUpdate.ReadFeedAsync(huge,default),"unknown-length feed cap");
    using var fail = new HttpClient(new Fixture([],false,HttpStatusCode.NotFound));
    await Reject(()=>WindowsUpdate.ReadFeedAsync(fail,default),"feed unavailable");
    using var canceled = new CancellationTokenSource(); canceled.Cancel();
    await Reject(()=>WindowsUpdate.ReadFeedAsync(feed,canceled.Token),"cancellation");
    Console.WriteLine("Windows stable feed, version, signature, transport and staging checks passed; held-file write denial tested only on Windows.");
}
finally { dir.Delete(true); }

sealed class Fixture(byte[] data,bool unknownLength=false,HttpStatusCode status=HttpStatusCode.OK) : HttpMessageHandler
{
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        HttpContent content = unknownLength ? new StreamContent(new NonSeek(data)) : new ByteArrayContent(data);
        return Task.FromResult(new HttpResponseMessage(status){Content=content});
    }
    private sealed class NonSeek(byte[] data):MemoryStream(data)
    { public override bool CanSeek => false; }
}

sealed class Redirects(string[] destinations,byte[] data) : HttpMessageHandler
{
    public int Calls { get; private set; }
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        int index = Calls++;
        if (index >= destinations.Length) return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) {Content=new ByteArrayContent(data)});
        var response = new HttpResponseMessage(HttpStatusCode.Redirect);
        response.Headers.Location = new Uri(destinations[index],UriKind.RelativeOrAbsolute);
        return Task.FromResult(response);
    }
}

sealed class ProbeClock : TimeProvider
{
    public long Now;
    public long WallOffset;
    public override long TimestampFrequency => TimeSpan.TicksPerSecond;
    public override long GetTimestamp() => Now;
    public override DateTimeOffset GetUtcNow() => new DateTimeOffset(2026, 1, 1, 0, 0, 0, TimeSpan.Zero).AddTicks(Now + WallOffset);
}
sealed class InlineProgress : IProgress<int>
{
    public List<int> Values { get; } = [];
    public CancellationTokenSource? CancelOnReport { get; init; }
    public void Report(int value) { Values.Add(value); CancelOnReport?.Cancel(); }
}
