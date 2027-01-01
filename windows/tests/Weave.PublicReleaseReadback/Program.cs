// Post-publication only. Exact installed 0.5.13 production parser and fixed network origin.
using System.Security.Cryptography;
using System.Text.Json;
using Weave.Windows.Core;

if (args is not ["--live-public-stable",var versionText,var expectedFeedSha,var expectedInstallerSha,var expectedBytesText,var derPath,var ownedRoot])
    throw new ArgumentException("Exact immutable released candidate inputs required.");
if(!OperatingSystem.IsWindows() || Environment.GetEnvironmentVariable("GITHUB_ACTIONS")!="true" || Environment.GetEnvironmentVariable("RUNNER_OS")!="Windows" || Environment.GetEnvironmentVariable("GITHUB_REPOSITORY")!="sundaysebasidian-byte/weave-client" || Environment.GetEnvironmentVariable("GITHUB_RUN_ATTEMPT")!="1" || Environment.GetEnvironmentVariable("GITHUB_EVENT_NAME")!="push" || !(Environment.GetEnvironmentVariable("GITHUB_REF")??"").StartsWith("refs/heads/windows/qa-public-readback-",StringComparison.Ordinal))
    throw new InvalidOperationException("Disposable Windows hosted release smoke only.");
if(!Version.TryParse(versionText,out var version)||version.Build<0||version.Revision!=-1||version.ToString()!=versionText||version.CompareTo(new Version(0,5,13))<=0)
    throw new ArgumentException("Exact newer three-part public version required.");
static bool Hex(string s)=>s.Length==64&&s.All(c=>c is >= '0' and <= '9' or >= 'a' and <= 'f');
static string Sha(byte[] b)=>Convert.ToHexStringLower(SHA256.HashData(b));
if(!Hex(expectedFeedSha)||!Hex(expectedInstallerSha)||!long.TryParse(expectedBytesText,out long expectedBytes)||expectedBytes<=0||expectedBytes>WindowsUpdate.MaxPackageBytes)
    throw new ArgumentException("Exact public artifact pins required.");
if(!Path.IsPathFullyQualified(ownedRoot)||!Path.IsPathFullyQualified(derPath))throw new ArgumentException("Absolute task-owned paths required.");
var root=Path.GetFullPath(ownedRoot);var runner=Path.GetFullPath(Environment.GetEnvironmentVariable("RUNNER_TEMP")??throw new InvalidOperationException("No owned runner temp"));
if(!string.Equals(Path.GetDirectoryName(root),runner,StringComparison.OrdinalIgnoreCase)||Path.GetFileName(root)!="weave-public-release-readback")throw new InvalidOperationException("Exact fresh test root required.");
if(Directory.Exists(root)||File.Exists(root))throw new InvalidOperationException("Existing staging root must not be overwritten.");
var der=File.ReadAllBytes(derPath);if(der.Length!=422||Sha(der)!="2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873")throw new InvalidDataException("Exact deployed old K0 required.");
using var budget=new CancellationTokenSource(TimeSpan.FromMinutes(5));var ct=budget.Token;
using var http=WindowsUpdate.CreateHttpClient();var wire=await WindowsUpdate.ReadFeedAsync(http,ct);if(Sha(wire)!=expectedFeedSha)throw new InvalidDataException("Actual public feed differs from independently signed candidate");
var release=WindowsUpdate.Read(wire,der);if(release.Version!=version||!release.IsNewerThan(new Version(0,5,13))||release.Size!=expectedBytes)throw new InvalidDataException("Actual old updater does not see exact released candidate");
using(UpdateFiles.PinDirectories(root,create:true))
{
 string file=Path.Combine(root,"Weave-Setup.exe");try{
  await release.StageAsync(http,file,ct);
  await using(var held=await release.AcquireVerifiedAsync(file,ct)){
   if(held.Length!=expectedBytes)throw new InvalidDataException("Actual public installer size mismatch");
   held.Position=0; // AcquireVerifiedAsync already hashed to EOF. Independently re-hash the same held bytes from the start.
   var hash=Convert.ToHexStringLower(await SHA256.HashDataAsync(held,ct));if(hash!=expectedInstallerSha)throw new CryptographicException("Actual public installer digest mismatch");
   Console.WriteLine(JsonSerializer.Serialize(new{scope="Actual production old updater public fixed HTTPS feed and download only; not GUI/installer",version=release.Version.ToString(),feedSHA256=expectedFeedSha,installerSHA256=hash,bytes=held.Length,actualOldParser=true,actualPublicTransport=true,actualGuiOffer=false,actualInstallation=false}));
  }
 }finally{if(File.Exists(file))File.Delete(file);}
}
if(Directory.Exists(root))Directory.Delete(root,false);
