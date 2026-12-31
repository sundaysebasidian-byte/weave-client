using System.Net;
using System.Security.Cryptography;

namespace Weave.Windows.Core;

public enum ConnectionHealthState { Unchecked, Checking, Reachable, ProxyUnconfirmed, TunUnconfirmed }

/// <summary>Bounded checks after explicit connection/recheck or a debounced network/resume event.
/// No cookies, identifiers, direct fallback for the proxy check, periodic polling, or TLS bypass.</summary>
public static class ConnectionHealth
{
    private static readonly string[] Targets = ["https://www.google.com/generate_204", "https://www.youtube.com/generate_204"];
    // The two historic 204 endpoints belong to one network family. Delay the
    // existing project's tiny signed-feed check so a fast 204 requires no
    // extra request. All candidates share the original eight-second budget.
    private static readonly TimeSpan SignedFallbackDelay = TimeSpan.FromMilliseconds(350);

    public static async Task<ConnectionHealthState> CheckAsync(ConnectionEndpoint bundle, CancellationToken token, byte[]? enrolledUpdateKey = null)
    {
        using var proxyHandler = new SocketsHttpHandler
        {
            UseProxy = true, Proxy = new WebProxy($"http://127.0.0.1:{bundle.MixedPort}"),
            AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(5),
        };
        using var proxyClient = new HttpClient(proxyHandler) { Timeout = Timeout.InfiniteTimeSpan };
        return await CheckPathsAsync(proxyClient, bundle.RequiresTun, CreateWindowsRouteClient, token, enrolledUpdateKey).ConfigureAwait(false);
    }

    // The second check runs only for a TUN session after a successful explicit proxy check.
    // UseProxy=false does not observe which interface, DNS resolver, or route handles it.
    private static HttpClient CreateWindowsRouteClient() => new(new SocketsHttpHandler {
        UseProxy = false, AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(5)
    }) { Timeout = Timeout.InfiniteTimeSpan };

    internal static async Task<ConnectionHealthState> CheckPathsAsync(
        HttpClient proxyClient, bool requiresTun, Func<HttpClient> createWindowsRouteClient, CancellationToken token, byte[]? enrolledUpdateKey = null)
    {
        if (!await AnyEvidenceAsync(proxyClient, Targets, token, enrolledUpdateKey).ConfigureAwait(false)) return ConnectionHealthState.ProxyUnconfirmed;
        if (!requiresTun) return ConnectionHealthState.Reachable;
        using var windowsClient = createWindowsRouteClient();
        return await AnyEvidenceAsync(windowsClient, Targets, token, enrolledUpdateKey).ConfigureAwait(false)
            ? ConnectionHealthState.Reachable : ConnectionHealthState.TunUnconfirmed;
    }

    public static Task<bool> AnyReachableAsync(HttpClient client, IEnumerable<string> targets, CancellationToken token) =>
        AnyEvidenceAsync(client, targets, token, null);

    private static async Task<bool> AnyEvidenceAsync(HttpClient client, IEnumerable<string> targets, CancellationToken token, byte[]? enrolledUpdateKey)
    {
        token.ThrowIfCancellationRequested();
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(8));
        var pending = targets.Select(async url =>
        {
            try
            {
                using var response = await client.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
                // Only successful HTTPS responses confirm the check. A proxy-generated
                // 502, captive portal redirect, or 403 is not proof of working Internet.
                // The endpoints are generate_204; a captive portal often answers with a 200 HTML login page.
                return response.StatusCode == HttpStatusCode.NoContent;
            }
            catch (Exception error) when (error is HttpRequestException or OperationCanceledException) { return false; }
        }).ToList();
        if (enrolledUpdateKey is { Length: > 0 and <= 2048 } && !pending.Any(p => p.IsCompletedSuccessfully && p.Result))
            pending.Add(SignedOfficialProbeAsync(client, enrolledUpdateKey, timeout.Token));
        var success = false;
        while (pending.Count > 0)
        {
            var completed = await Task.WhenAny(pending).ConfigureAwait(false);
            pending.Remove(completed);
            if (await completed.ConfigureAwait(false)) { success = true; timeout.Cancel(); break; }
        }
        await Task.WhenAll(pending).ConfigureAwait(false);
        token.ThrowIfCancellationRequested();
        return success;
    }

    // Read one already-owned public update URL using the SAME supplied client.
    // Only exact original-key verification counts; never stage an update,
    // send user data, inspect destinations, or relax TLS/redirect policy.
    // A 200 HTML portal, bad signature, redirect, or oversized body is negative.
    internal static async Task<bool> SignedOfficialProbeAsync(HttpClient client, byte[] enrolledUpdateKey, CancellationToken token)
    {
        try
        {
            await Task.Delay(SignedFallbackDelay, token).ConfigureAwait(false);
            using var response = await client.GetAsync(WindowsUpdate.Feed, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
            if (response.StatusCode != HttpStatusCode.OK || response.Content.Headers.ContentLength > WindowsUpdate.MaxFeedBytes) return false;
            await using var stream = await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
            var bytes = new byte[WindowsUpdate.MaxFeedBytes + 1];
            var total = 0;
            while (total < bytes.Length)
            {
                var count = await stream.ReadAsync(bytes.AsMemory(total), token).ConfigureAwait(false);
                if (count == 0) break;
                total += count;
            }
            if (total == 0 || total > WindowsUpdate.MaxFeedBytes) return false;
            _ = WindowsUpdate.Read(bytes.AsSpan(0, total).ToArray(), enrolledUpdateKey);
            token.ThrowIfCancellationRequested();
            return true;
        }
        catch (Exception error) when (error is HttpRequestException or InvalidDataException or IOException or CryptographicException or OperationCanceledException)
        { return false; }
    }

    public static string Description(ConnectionHealthState state) => state switch
    {
        ConnectionHealthState.Checking => L.T("正在核验实际网络连接…"),
        ConnectionHealthState.Reachable => L.T("HTTPS 检测已通过；不代表所选出口、所有网站可达或无泄漏。"),
        ConnectionHealthState.ProxyUnconfirmed => L.T("W-N01：内核已运行，检测站点暂未确认；其他网站仍可能可用。请测试所选节点，并检查 DNS 或链式代理；未自动改走直连。"),
        ConnectionHealthState.TunUnconfirmed => L.T("W-N02：HTTPS 检测经 Weave 代理通过；不指定代理、由 Windows 选路时未通过，原因未确定。若网页打不开，请在「隐私」页点「检查系统代理」。"),
        _ => "",
    };
}
