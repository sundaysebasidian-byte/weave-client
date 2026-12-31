using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Xml;

namespace Weave.Windows.Core;

/// <summary>A folder on a WebDAV server, chosen by the user, and the passphrase of the backups in it. Only ever stored encrypted.</summary>
internal sealed record BackupFolderSettings(string Address, string User, string Password, string Passphrase, bool Automatic)
{
    /// <summary>Of the last upload, so that an unchanged state is not uploaded again.</summary>
    public string Digest { get; init; } = "";
    public DateTimeOffset? UploadedAt { get; init; }

    /// <summary>The entries must be written with a fixed time.</summary>
    internal static string DigestOf(IReadOnlyDictionary<string, string> entries) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(
        string.Join('\0', entries.OrderBy(entry => entry.Key, StringComparer.Ordinal).Select(entry => entry.Value)))));
}

/// <summary>The few WebDAV requests that a folder of backups needs. Files are only added, never replaced or deleted.</summary>
internal sealed partial class BackupFolder : IDisposable
{
    private readonly HttpClient _http;
    private readonly Uri _folder;

    [GeneratedRegex(@"^weave-([0-9]{13})-[0-9a-f]{12}\.weavebackup\z")]
    private static partial Regex FileName();

    internal BackupFolder(BackupFolderSettings settings, HttpMessageHandler? handler = null)
    {
        var address = settings.Address.Trim();
        if (!Uri.TryCreate(address.EndsWith('/') ? address : address + "/", UriKind.Absolute, out var folder) || folder.Scheme != "https" ||
            folder.UserInfo.Length > 0 || folder.Query.Length > 0 || folder.Fragment.Length > 0)
            throw new InvalidDataException(L.T("WebDAV 地址应是 https:// 开头的文件夹地址。"));
        BackupFile.RequirePassphrase(settings.Passphrase);
        _folder = folder;
        // A redirect would hand the password to another address.
        _http = new HttpClient(handler ?? new SocketsHttpHandler { AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(15) })
        { Timeout = TimeSpan.FromSeconds(90), MaxResponseContentBufferSize = BackupFile.MaxBytes };
        if (settings.User.Length > 0)
            _http.DefaultRequestHeaders.Authorization = new("Basic", Convert.ToBase64String(Encoding.UTF8.GetBytes(settings.User + ":" + settings.Password)));
    }

    internal static DateTimeOffset Time(string name) => DateTimeOffset.FromUnixTimeMilliseconds(long.Parse(FileName().Match(name).Groups[1].ValueSpan));

    /// <summary>File names, newest first.</summary>
    internal async Task<string[]> ListAsync(CancellationToken token)
    {
        using var request = new HttpRequestMessage(new("PROPFIND"), _folder)
        { Content = new StringContent("<D:propfind xmlns:D=\"DAV:\"><D:prop><D:getlastmodified/></D:prop></D:propfind>", Encoding.UTF8, "application/xml") };
        request.Headers.Add("Depth", "1");
        using var response = await SendAsync(request, token).ConfigureAwait(false);
        var names = new HashSet<string>(StringComparer.Ordinal);
        try
        {
            using var reader = XmlReader.Create(await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false),
                new() { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null });
            while (reader.ReadToFollowing("href", "DAV:"))
                if (Uri.UnescapeDataString(reader.ReadElementContentAsString().Trim()).Split('/')[^1] is var name && FileName().IsMatch(name)) names.Add(name);
        }
        catch (XmlException) { throw new IOException(L.T("这个地址没有返回文件夹内容，请检查 WebDAV 地址。")); }
        return names.OrderDescending(StringComparer.Ordinal).Take(100).ToArray();
    }

    internal async Task UploadAsync(byte[] file, DateTimeOffset now, CancellationToken token)
    {
        var name = FormattableString.Invariant($"weave-{now.ToUnixTimeMilliseconds():D13}-{Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(6))}.weavebackup");
        using var request = new HttpRequestMessage(HttpMethod.Put, new Uri(_folder, name)) { Content = new ByteArrayContent(file) };
        request.Content.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        request.Headers.IfNoneMatch.Add(EntityTagHeaderValue.Any);
        using var response = await SendAsync(request, token).ConfigureAwait(false);
    }

    internal async Task<byte[]> DownloadAsync(string name, CancellationToken token)
    {
        if (!FileName().IsMatch(name)) throw BackupFile.NotABackup();
        using var response = await SendAsync(new(HttpMethod.Get, new Uri(_folder, name)), token).ConfigureAwait(false);
        return await response.Content.ReadAsByteArrayAsync(token).ConfigureAwait(false);
    }

    private async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
    {
        HttpResponseMessage response;
        try { response = await _http.SendAsync(request, token).ConfigureAwait(false); }
        catch (Exception error) when (error is HttpRequestException || error is OperationCanceledException && !token.IsCancellationRequested)
        { throw new IOException(L.T("连不上 WebDAV 服务器，请检查地址和网络。"), error); }
        if (response.IsSuccessStatusCode) return response;
        var status = response.StatusCode;
        response.Dispose();
        throw new IOException(status switch
        {
            HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden => L.T("WebDAV 服务器不接受这个用户名或密码。"),
            HttpStatusCode.NotFound or HttpStatusCode.Conflict => L.T("WebDAV 服务器上没有这个文件夹。"),
            HttpStatusCode.InsufficientStorage => L.T("WebDAV 服务器空间不足。"),
            _ => L.F($"WebDAV 服务器返回 HTTP {(int)status}。"),
        });
    }

    public void Dispose() => _http.Dispose();
}
