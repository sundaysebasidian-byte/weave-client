using System.Diagnostics;
using System.Net;
using System.Text.Json;

namespace Weave.Windows.Core;

public sealed record DiagnosticTarget(string Name, string Url, int? ExpectedStatus = null);

public enum ProbeFailure { Timeout, Dns, Tls, Connection, InvalidResponse, Unknown, ProxyAuthentication, ProxyTunnel }

/// <summary>What one check amounts to. A failed request says nothing about the site, so it is told apart from an unexpected answer.</summary>
public enum ProbeEvidence { Pending, Verified, Review, Failed }

public sealed record ProbeResult(string Name, string Result, long? Milliseconds = null, int? HttpStatus = null, ProbeFailure? Failure = null, bool Pending = false) : System.ComponentModel.INotifyPropertyChanged
{
    public DateTimeOffset MeasuredAt { get; } = DateTimeOffset.Now;
    private int? ExpectedStatus => NetworkDiagnostics.ExpectedStatuses.GetValueOrDefault(Name);
    public bool EndpointVerified => !Pending && HttpStatus is >= 200 and < 300 &&
        (ExpectedStatus is null || HttpStatus == ExpectedStatus);
    public event System.ComponentModel.PropertyChangedEventHandler? PropertyChanged;
    public bool ExitVerified => !Pending && (Name == "代理出口 IPv4" ? NetworkDiagnostics.IsExpectedExitAddress(Result, false) :
        Name == "代理出口 IPv6" && NetworkDiagnostics.IsExpectedExitAddress(Result, true));
    public string DisplayTitle => L.T(Name);
    public string EvidenceLabel => L.T(Pending ? "尚未检测" : EndpointVerified || ExitVerified ? "已确认" : "需复核");
    public ProbeEvidence Evidence => Pending ? ProbeEvidence.Pending : EndpointVerified || ExitVerified ? ProbeEvidence.Verified :
        Failure is not null ? ProbeEvidence.Failed : ProbeEvidence.Review;
    /// <summary>The short word on the result card.</summary>
    public string EvidenceShort => Evidence == ProbeEvidence.Failed ? L.T("失败") : EvidenceLabel;
    public string Icon => Name.StartsWith("代理出口", StringComparison.Ordinal) ? "\uE015" : "\uE01F";
    public void RefreshLanguage()
    {
        foreach (var property in new[] { nameof(Summary), nameof(Details), nameof(DisplayTitle), nameof(EvidenceLabel), nameof(EvidenceShort) })
            PropertyChanged?.Invoke(this, new(property));
    }
    public string Summary => $"{DisplayTitle} · {Details}";
    public string Details
    {
        get
        {
            if (Pending) return "—";
            var result = HttpStatus is { } status ? EndpointVerified ? L.F($"可达 · HTTP {status}") :
                status is >= 200 and < 300 && ExpectedStatus is { } expected ? L.F($"HTTP {status} · 预期 HTTP {expected}") :
                status is >= 300 and < 400 ? $"HTTP {status} · {L.T("发生重定向，最终服务尚未验证")}" :
                L.F($"服务器已响应 HTTP {status}，不代表解锁") : L.T(Result);
            return Milliseconds is { } ms ? $"{result} · {ms} ms" : result;
        }
    }
}

/// <summary>User initiated only. Every request uses this session's proxy. No direct fallback.</summary>
public static class NetworkDiagnostics
{
    public static IReadOnlyList<DiagnosticTarget> Targets { get; } = new DiagnosticTarget[]
    {
        new("Google", "https://www.google.com/generate_204", 204), new("YouTube", "https://www.youtube.com"),
        new("ChatGPT", "https://chatgpt.com"), new("Claude", "https://claude.ai"),
        new("X", "https://x.com"), new("TikTok", "https://www.tiktok.com"),
        new("Netflix", "https://www.netflix.com"), new("Facebook", "https://www.facebook.com"),
        new("Disney+", "https://www.disneyplus.com"),
    };

    internal static IReadOnlyDictionary<string, int?> ExpectedStatuses { get; } =
        Targets.ToDictionary(target => target.Name, target => target.ExpectedStatus, StringComparer.Ordinal);

    // Both IP lookups go through the same local proxy. Their failures cannot diagnose
    // the Windows network stacks, even if all website requests also fail.
    public static string CompletionText(IReadOnlyList<ProbeResult> results)
    {
        // Only attribute a whole run when both named exit lookups and every website
        // actually reached this outcome. Unknown/pending rows must not fill the gaps.
        bool TunnelFailure(ProbeResult row) => !row.Pending &&
            row.Failure is ProbeFailure.ProxyAuthentication or ProbeFailure.ProxyTunnel;
        var completeRoster = results.Count == Targets.Count + 2 && results.All(row => !row.Pending) &&
            Targets.Select(target => target.Name).Append("代理出口 IPv4").Append("代理出口 IPv6")
                .All(name => results.Any(row => row.Name == name));
        if (completeRoster && results.All(TunnelFailure))
            return results.All(row => row.Failure == ProbeFailure.ProxyAuthentication)
                ? L.T("代理需要身份验证，未建立 HTTPS 隧道。请检查当前代理配置；网站和出口状态仍未确认。")
                : L.T("代理未建立 HTTPS 隧道。请检查当前代理连接；本次没有验证网站或出口状态。");
        if (completeRoster)
        {
            var v4 = results.Single(row => row.Name == "代理出口 IPv4");
            var v6 = results.Single(row => row.Name == "代理出口 IPv6");
            // The two IP endpoints share the same local proxy. A split result
            // says which lookup was verified, not which Windows stack works.
            bool Confirmed(ProbeResult row) => row.ExitVerified && row.Failure is null && row.HttpStatus is null;
            bool Unconfirmed(ProbeResult row) => !row.ExitVerified && row.Failure is not null && row.HttpStatus is null;
            if ((Confirmed(v4) && Unconfirmed(v6)) || (Confirmed(v6) && Unconfirmed(v4)))
            {
                var confirmed = Confirmed(v4) ? "IPv4" : "IPv6";
                var unconfirmed = Confirmed(v4) ? "IPv6" : "IPv4";
                return results.Any(row => row.EndpointVerified && row.Failure is null && ExpectedStatuses.ContainsKey(row.Name))
                    ? L.F($"代理出口 {confirmed} 已确认，{unconfirmed} 未确认，且有网站通过检测。两项共用本地代理，不代表系统双栈状态。")
                    : L.F($"代理出口 {confirmed} 已确认，{unconfirmed} 未确认，但无网站通过检测。两项共用本地代理，不代表系统双栈状态；若网页打不开，可检查系统代理。");
            }
        }
        bool MissingExit(string name) => results.Any(row => row.Name == name && !row.Pending && !row.ExitVerified);
        if (MissingExit("代理出口 IPv4") && MissingExit("代理出口 IPv6"))
            return results.Any(row => row.EndpointVerified && ExpectedStatuses.ContainsKey(row.Name))
                ? L.T("网站检测已有成功结果，但没有查到出口 IP。两个 IP 查询共用本地代理，不等于系统 IPv4 和 IPv6 都断了。")
                : L.T("两个出口 IP 都未确认，且没有网站通过检测。请先检查当前代理连接；这不是对系统 IPv4 和 IPv6 的独立测试。");
        return L.T("本次检测已完成；可达不代表解锁或无泄漏");
    }

    public static async Task<IReadOnlyList<ProbeResult>> RunAsync(ConnectionEndpoint bundle, CancellationToken token,
        IProgress<ProbeResult>? progress = null)
    {
        using var handler = new SocketsHttpHandler
        {
            Proxy = new WebProxy($"http://127.0.0.1:{bundle.MixedPort}"), UseProxy = true,
            AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(5),
        };
        using var client = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(8), MaxResponseContentBufferSize = 32 * 1024 };
        return await RunUsingClientAsync(client, token, progress).ConfigureAwait(false);
    }

    public static Task<IReadOnlyList<ProbeResult>> RunUsingClientAsync(HttpClient client, CancellationToken token,
        IProgress<ProbeResult>? progress = null) =>
        RunUsingClientAsync(client, token, progress, beforeAdmissionCheck: null);

    // Closed diagnostic tests can pause at the actual successful semaphore
    // admission boundary. The production entry never supplies this observer.
    internal static async Task<IReadOnlyList<ProbeResult>> RunUsingClientAsync(HttpClient client, CancellationToken token,
        IProgress<ProbeResult>? progress, Func<string, ValueTask>? beforeAdmissionCheck)
    {
        using var gate = new SemaphoreSlim(3);
        async Task<ProbeResult> WebsiteAsync(DiagnosticTarget target)
        {
            await gate.WaitAsync(token).ConfigureAwait(false);
            var clock = Stopwatch.StartNew();
            try
            {
                if (beforeAdmissionCheck is not null) await beforeAdmissionCheck(target.Name).ConfigureAwait(false);
                token.ThrowIfCancellationRequested();
                using var response = await client.GetAsync(target.Url, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
                var status = (int)response.StatusCode;
                return new ProbeResult(target.Name, "", clock.ElapsedMilliseconds, status);
            }
            catch (Exception error) when (error is HttpRequestException or OperationCanceledException)
            {
                token.ThrowIfCancellationRequested();
                var failure = ClassifyFailure(error);
                return new ProbeResult(target.Name, FailureText(failure), clock.ElapsedMilliseconds, Failure: failure);
            }
            finally { gate.Release(); }
        }
        async Task<ProbeResult> IpAsync(bool ipv6)
        {
            var name = ipv6 ? "代理出口 IPv6" : "代理出口 IPv4";
            await gate.WaitAsync(token).ConfigureAwait(false);
            // Start after the shared slot is acquired. This is request duration, not queue time or node ping.
            var clock = Stopwatch.StartNew();
            ProbeResult Finish(string value, ProbeFailure? failure = null) => new(name, value, clock.ElapsedMilliseconds, Failure: failure);
            try
            {
                if (beforeAdmissionCheck is not null) await beforeAdmissionCheck(name).ConfigureAwait(false);
                token.ThrowIfCancellationRequested();
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
                deadline.CancelAfter(TimeSpan.FromSeconds(8));
                using var response = await client.GetAsync(ipv6 ? "https://api6.ipify.org?format=json" : "https://api4.ipify.org?format=json",
                    HttpCompletionOption.ResponseHeadersRead, deadline.Token).ConfigureAwait(false);
                if (response.StatusCode != HttpStatusCode.OK ||
                    response.Content.Headers.ContentLength is > MaxExitBodyBytes ||
                    (response.Content.Headers.ContentType?.MediaType is { } media &&
                     !media.Equals("application/json", StringComparison.OrdinalIgnoreCase) &&
                     !media.Equals("text/plain", StringComparison.OrdinalIgnoreCase)))
                    return Finish("响应无效", ProbeFailure.InvalidResponse);
                await using var stream = await response.Content.ReadAsStreamAsync(deadline.Token).ConfigureAwait(false);
                var bytes = new byte[MaxExitBodyBytes + 1];
                var size = await stream.ReadAtLeastAsync(bytes, bytes.Length, false, deadline.Token).ConfigureAwait(false);
                if (size > MaxExitBodyBytes) return Finish("响应无效", ProbeFailure.InvalidResponse);
                using var json = JsonDocument.Parse(bytes.AsMemory(0, size), new() { MaxDepth = 8 });
                var value = json.RootElement.GetProperty("ip").GetString();
                return IsExpectedExitAddress(value, ipv6) ? Finish(IPAddress.Parse(value!).ToString()) :
                    Finish("响应无效", ProbeFailure.InvalidResponse);
            }
            catch (Exception error) when (error is HttpRequestException or OperationCanceledException or IOException or JsonException or KeyNotFoundException or InvalidOperationException)
            {
                token.ThrowIfCancellationRequested();
                var failure = ClassifyFailure(error);
                return Finish(FailureText(failure), failure);
            }
            finally { gate.Release(); }
        }

        async Task<ProbeResult> PublishAsync(Task<ProbeResult> task)
        {
            var result = await task.ConfigureAwait(false);
            token.ThrowIfCancellationRequested();
            progress?.Report(result);
            return result;
        }
        // IP and website evidence settle independently; a broken IPv6 path cannot hide IPv4.
        var jobs = new[] { PublishAsync(IpAsync(false)), PublishAsync(IpAsync(true)) }
            .Concat(Targets.Select(target => PublishAsync(WebsiteAsync(target)))).ToArray();
        return await Task.WhenAll(jobs).ConfigureAwait(false);
    }

    public static ProbeFailure ClassifyFailure(Exception error) => error switch
    {
        OperationCanceledException => ProbeFailure.Timeout,
        HttpRequestException { HttpRequestError: HttpRequestError.ProxyTunnelError, StatusCode: HttpStatusCode.ProxyAuthenticationRequired }
            => ProbeFailure.ProxyAuthentication,
        HttpRequestException { HttpRequestError: HttpRequestError.ProxyTunnelError } => ProbeFailure.ProxyTunnel,
        HttpRequestException { HttpRequestError: HttpRequestError.NameResolutionError } => ProbeFailure.Dns,
        HttpRequestException { HttpRequestError: HttpRequestError.SecureConnectionError } => ProbeFailure.Tls,
        HttpRequestException { HttpRequestError: HttpRequestError.ConnectionError } or IOException => ProbeFailure.Connection,
        JsonException or KeyNotFoundException or InvalidOperationException => ProbeFailure.InvalidResponse,
        _ => ProbeFailure.Unknown,
    };

    private static string FailureText(ProbeFailure failure) => failure switch
    {
        ProbeFailure.Timeout => "连接超时",
        ProbeFailure.Dns => "域名解析失败",
        ProbeFailure.Tls => "TLS 握手失败",
        ProbeFailure.Connection => "连接失败",
        ProbeFailure.ProxyAuthentication => "代理要求身份验证",
        ProbeFailure.ProxyTunnel => "代理未建立 HTTPS 隧道",
        ProbeFailure.InvalidResponse => "响应无效",
        _ => "无法确认",
    };

    private const int MaxExitBodyBytes = 4096;

    public static bool IsExpectedExitAddress(string? value, bool ipv6)
    {
        if (!IPAddress.TryParse(value, out var address)) return false;
        // Require the family requested from the server and a literal, canonical dotted
        // quad for v4. IPAddress permissively accepts hex, octal and shortened forms.
        return ipv6
            ? address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetworkV6 &&
              !address.IsIPv4MappedToIPv6 && !value!.Contains('%') &&
              (address.GetAddressBytes()[0] & 0xe0) == 0x20 && PublicSubscriptionAddress.IsPublic(address)
            : address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork &&
              value!.Equals(address.ToString(), StringComparison.Ordinal) && PublicSubscriptionAddress.IsPublic(address);
    }
}
