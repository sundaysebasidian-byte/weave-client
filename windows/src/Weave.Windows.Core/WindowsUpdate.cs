using System.Buffers;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>The signed wire format deliberately has no remote-controlled paths, URLs or launch arguments.</summary>
public sealed class WindowsUpdate
{
    // Builds up to 0.5.15 read main's windows/releases/stable.txt, signed by a key that cannot leave one PC. That file stays
    // frozen at the first build that reads this feed, so any older build can still update to it and then move on.
    // This feed has its own branch because the release workflow may not push to the protected main.
    public static readonly Uri Feed = new("https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/windows-feed/stable-v2.txt");
    public const int MaxFeedBytes = 4096;
    const int MaxRedirects = 3;
    public const long MaxPackageBytes = 512L * 1024 * 1024;
    public Version Version { get; }
    public long Size { get; }
    private readonly byte[] digest;
    private WindowsUpdate(Version version, long size, byte[] digest)
        => (Version, Size, this.digest) = (version, size, digest);
    public Uri PackageUri => new($"https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v{Version}/Weave-Windows-{Version}-x64-Setup.exe");

    // Canonical printable ASCII lines, LF only; signature covers every prior byte including its final LF.
    public static WindowsUpdate Read(byte[] wire, byte[] publicKey)
    {
        if (wire.Length > MaxFeedBytes || wire.Any(b => b != 10 && (b < 32 || b > 126))) throw Bad();
        var text = Encoding.ASCII.GetString(wire);
        var lines = text.Split('\n');
        if (lines.Length != 8 || lines[7] != "" || lines[0] != "WEAVE-WINDOWS-UPDATE/1" || lines[1] != "stable" || lines[2] != "win-x64") throw Bad();
        if (!Version.TryParse(lines[3], out var version) || version.Build < 0 || version.Revision != -1 || version.ToString() != lines[3] ||
            version.Major > 65534 || version.Minor > 65534 || version.Build > 65534) throw Bad();
        if (!long.TryParse(lines[4], NumberStyles.None, CultureInfo.InvariantCulture, out var size) ||
            size.ToString(CultureInfo.InvariantCulture) != lines[4] || size is <= 0 or > MaxPackageBytes ||
            !Regex.IsMatch(lines[5], "^[0-9a-f]{64}$", RegexOptions.CultureInvariant) || lines[6].Contains(' ')) throw Bad();
        byte[] signature;
        try { signature = Convert.FromBase64String(lines[6]); }
        catch (FormatException) { throw Bad(); }
        using var rsa = RSA.Create();
        rsa.ImportSubjectPublicKeyInfo(publicKey, out var read);
        if (read != publicKey.Length || rsa.KeySize < 2048 || signature.Length != rsa.KeySize / 8 ||
            Convert.ToBase64String(signature) != lines[6] ||
            !rsa.VerifyData(wire.AsSpan(0,wire.Length-lines[6].Length-1), signature, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1))
            throw new CryptographicException("Update signature did not match the installed key.");
        return new(version,size,Convert.FromHexString(lines[5]));
    }

    public bool IsNewerThan(Version installed) => Version > new Version(installed.Major,installed.Minor,Math.Max(0,installed.Build));

    public static HttpClient CreateHttpClient() => new(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
    { Timeout = TimeSpan.FromMinutes(5) };

    private static async Task<HttpResponseMessage> FetchAsync(HttpClient client, Uri original, bool package, CancellationToken ct)
    {
        var current = original;
        for (int hops = 0; ; hops++)
        {
            var response = await client.GetAsync(current,HttpCompletionOption.ResponseHeadersRead,ct).ConfigureAwait(false);
            var status = (int)response.StatusCode;
            if (status is not (301 or 302 or 303 or 307 or 308)) return response;
            using (response)
            {
                var target = response.Headers.Location;
                if (hops >= MaxRedirects || target is null || !Uri.TryCreate(current,target,out var next) ||
                    next.Scheme != Uri.UriSchemeHttps || !next.IsDefaultPort || next.UserInfo.Length != 0 || next.Fragment.Length != 0 ||
                    !(next == original || package && next.Host is ("release-assets.githubusercontent.com" or "objects.githubusercontent.com")))
                    throw Bad();
                current = next;
            }
        }
    }

    public static async Task<byte[]> ReadFeedAsync(HttpClient client, CancellationToken ct)
    {
        using var response = await FetchAsync(client,Feed,package:false,ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        if (response.Content.Headers.ContentLength > MaxFeedBytes) throw Bad();
        await using var input = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        using var output = new MemoryStream();
        await CopyBoundedAsync(input,output,MaxFeedBytes,ct).ConfigureAwait(false);
        return output.ToArray();
    }

    public async Task StageAsync(HttpClient client,string output,CancellationToken ct,IProgress<int>? percentage = null)
    {
        using var response = await FetchAsync(client,PackageUri,package:true,ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        if (response.Content.Headers.ContentLength is long size && size != Size) throw Bad();
        await using var input = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        await using var file = new FileStream(output,FileMode.CreateNew,FileAccess.Write,FileShare.None,65536,true);
        if (await CopyBoundedAsync(input,file,Size,ct,percentage).ConfigureAwait(false) != Size) throw Bad();
    }

    // Verify bytes from an already opened *read-only* share; caller keeps handle across ShellExecute/UAC.
    public async Task<FileStream> AcquireVerifiedAsync(string path,CancellationToken ct)
    {
        var file = UpdateFiles.OpenForVerification(path);
        try
        {
            if (file.Length != Size || !CryptographicOperations.FixedTimeEquals(await SHA256.HashDataAsync(file,ct).ConfigureAwait(false),digest))
                throw new CryptographicException("Update content did not match the signed digest.");
            return file;
        }
        catch { await file.DisposeAsync().ConfigureAwait(false); throw; }
    }

    static async Task<long> CopyBoundedAsync(Stream input,Stream output,long max,CancellationToken ct,IProgress<int>? percentage = null)
    {
        var buffer = ArrayPool<byte>.Shared.Rent((int)Math.Min(max + 1,65536));
        try
        {
            long total = 0;
            int lastPercentage = 0;
            while (true)
            {
                int count = await input.ReadAsync(buffer.AsMemory(0,(int)Math.Min(buffer.Length,max-total+1)),ct).ConfigureAwait(false);
                if (count == 0) return total;
                if (count > max-total) throw Bad();
                await output.WriteAsync(buffer.AsMemory(0,count),ct).ConfigureAwait(false);
                total += count;
                if (percentage is not null)
                {
                    var current = (int)(total * 100 / max);
                    if (current > lastPercentage) { lastPercentage = current; percentage.Report(current); }
                }
            }
        }
        finally { ArrayPool<byte>.Shared.Return(buffer); }
    }
    static InvalidDataException Bad() => new("Invalid Windows stable update.");
}
