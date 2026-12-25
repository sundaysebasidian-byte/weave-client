using System.Net;

namespace Weave.Windows.Core;

public enum ConnectionHealthState { Unchecked, Checking, Reachable, ProxyUnconfirmed, TunUnconfirmed }

/// <summary>Bounded checks after explicit connection/recheck or a debounced network/resume event.
/// No cookies, identifiers, direct fallback for the proxy check, periodic polling, or TLS bypass.</summary>
public static class ConnectionHealth
{
    private static readonly string[] Targets = ["https://www.google.com/generate_204", "https://www.youtube.com/generate_204"];

    public static async Task<ConnectionHealthState> CheckAsync(ConnectionEndpoint bundle, CancellationToken token)
    {
        using var proxyHandler = new SocketsHttpHandler
        {
            UseProxy = true, Proxy = new WebProxy($"http://127.0.0.1:{bundle.MixedPort}"),
            AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(5),
        };
        using var proxyClient = new HttpClient(proxyHandler) { Timeout = Timeout.InfiniteTimeSpan };
        return await CheckPathsAsync(proxyClient, bundle.RequiresTun, CreateWindowsRouteClient, token).ConfigureAwait(false);
    }

    // The second check runs only for a TUN session after a successful explicit proxy check.
    // UseProxy=false does not observe which interface, DNS resolver, or route handles it.
    private static HttpClient CreateWindowsRouteClient() => new(new SocketsHttpHandler {
        UseProxy = false, AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(5)
    }) { Timeout = Timeout.InfiniteTimeSpan };

    internal static async Task<ConnectionHealthState> CheckPathsAsync(
        HttpClient proxyClient, bool requiresTun, Func<HttpClient> createWindowsRouteClient, CancellationToken token)
    {
        if (!await AnyReachableAsync(proxyClient, Targets, token).ConfigureAwait(false)) return ConnectionHealthState.ProxyUnconfirmed;
        if (!requiresTun) return ConnectionHealthState.Reachable;
        using var windowsClient = createWindowsRouteClient();
        return await AnyReachableAsync(windowsClient, Targets, token).ConfigureAwait(false)
            ? ConnectionHealthState.Reachable : ConnectionHealthState.TunUnconfirmed;
    }

    public static async Task<bool> AnyReachableAsync(HttpClient client, IEnumerable<string> targets, CancellationToken token)
    {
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

    public static string Description(ConnectionHealthState state) => state switch
    {
        ConnectionHealthState.Checking => L.T("正在核验实际网络连接…"),
        ConnectionHealthState.Reachable => L.T("HTTPS 连通性已确认；不代表所有网站可达或无泄漏。"),
        ConnectionHealthState.ProxyUnconfirmed => L.T("W-N01：内核已运行，但未确认出口可达。请测试所选节点，并检查 DNS 或链式代理；未自动改走直连。"),
        ConnectionHealthState.TunUnconfirmed => L.T("W-N02：经 Weave 代理的 HTTPS 检测通过了；不指定代理、让 Windows 选路时，同一组网址均未通过检测。原因未确定。若网页打不开，可在「隐私」页点「检查系统代理」。"),
        _ => "",
    };
}
