using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core;

/// <summary>Per-session authenticated loopback API, never exposed to the LAN.</summary>
public sealed partial class MihomoController : IDisposable
{
    private readonly HttpClient _client;
    private readonly IReadOnlySet<string> _proxyTrafficLeaves;
    private readonly DefaultAutomaticExit? _defaultAutomaticExit;
    public MihomoController(RuntimeBundle bundle, HttpMessageHandler? handler = null)
    {
        _proxyTrafficLeaves = bundle.ProxyTrafficLeaves;
        _defaultAutomaticExit = bundle.DefaultAutomaticExit;
        _client = new HttpClient(handler ?? new SocketsHttpHandler { UseProxy = false, AllowAutoRedirect = false })
        {
            BaseAddress = new Uri($"http://127.0.0.1:{bundle.ControllerPort}/"),
            Timeout = Timeout.InfiniteTimeSpan,
        };
        _client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", bundle.ControllerSecret);
    }

    public async Task<bool> IsReadyAsync(RuntimeBundle bundle, CancellationToken cancellationToken) =>
        (await ReadEffectiveConfigurationAsync(bundle, cancellationToken).ConfigureAwait(false)) is not null;

    // This is effective controller configuration, not Windows adapter or Internet readiness.
    internal async Task<TunCoreIpv6Configuration?> ReadEffectiveConfigurationAsync(RuntimeBundle bundle, CancellationToken cancellationToken)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(3));
        using var response = await _client.GetAsync("configs", timeout.Token).ConfigureAwait(false);
        if (response.StatusCode != HttpStatusCode.OK) return null;
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync(timeout.Token).ConfigureAwait(false),
            new JsonDocumentOptions { AllowDuplicateProperties = false });
        var root = json.RootElement;
        var configured = root.ValueKind == JsonValueKind.Object && root.TryGetProperty("mixed-port", out var port) &&
            port.ValueKind == JsonValueKind.Number && port.TryGetInt32(out var portValue) && portValue == bundle.MixedPort;
        if (!configured) return null;
        var effective = bundle.RequiresTun ? TunReadiness.EffectiveConfiguration(bundle, root) : TunCoreIpv6Configuration.NotRequested;
        if (effective is null || bundle.ProviderNodeCounts.Count == 0) return effective;
        using var providersResponse = await _client.GetAsync("providers/proxies", timeout.Token).ConfigureAwait(false);
        if (!providersResponse.IsSuccessStatusCode) return null;
        using var providersJson = JsonDocument.Parse(await providersResponse.Content.ReadAsStringAsync(timeout.Token).ConfigureAwait(false));
        if (providersJson.RootElement.ValueKind != JsonValueKind.Object ||
            !providersJson.RootElement.TryGetProperty("providers", out var providers) || providers.ValueKind != JsonValueKind.Object) return null;
        foreach (var expected in bundle.ProviderNodeCounts)
        {
            if (!providers.TryGetProperty(expected.Key, out var provider) || provider.ValueKind != JsonValueKind.Object ||
                !provider.TryGetProperty("proxies", out var nodes) || nodes.ValueKind != JsonValueKind.Array ||
                nodes.GetArrayLength() != expected.Value) return null;
        }
        if (bundle.RequiredSelections.Count > 0)
        {
            using var proxiesResponse = await _client.GetAsync("proxies", timeout.Token).ConfigureAwait(false);
            if (!proxiesResponse.IsSuccessStatusCode) return null;
            using var proxyJson = JsonDocument.Parse(await proxiesResponse.Content.ReadAsStringAsync(timeout.Token).ConfigureAwait(false));
            if (proxyJson.RootElement.ValueKind != JsonValueKind.Object ||
                !proxyJson.RootElement.TryGetProperty("proxies", out var proxies) || proxies.ValueKind != JsonValueKind.Object) return null;
            foreach (var expected in bundle.RequiredSelections)
            {
                if (!proxies.TryGetProperty(expected.Key, out var group) || group.ValueKind != JsonValueKind.Object ||
                    !group.TryGetProperty("now", out var selected) || selected.ValueKind != JsonValueKind.String ||
                    selected.GetString() != expected.Value) return null;
            }
            foreach(var expected in bundle.RequiredOrderedGroupMembers)
            {
                if(!proxies.TryGetProperty(expected.Key,out var group)||group.ValueKind!=JsonValueKind.Object||
                    !group.TryGetProperty("all",out var all)||all.ValueKind!=JsonValueKind.Array||
                    all.GetArrayLength()!=expected.Value.Length) return null;
                if(!all.EnumerateArray().Select(v=>v.ValueKind==JsonValueKind.String?v.GetString():null).SequenceEqual(expected.Value,StringComparer.Ordinal))return null;
            }
            foreach (var expected in bundle.RequiredGroupMembers)
            {
                if (!proxies.TryGetProperty(expected.Key,out var group)||group.ValueKind!=JsonValueKind.Object||
                    !group.TryGetProperty("all",out var all)||all.ValueKind!=JsonValueKind.Array||
                    all.GetArrayLength()!=expected.Value.Length) return null;
                var actual=new HashSet<string>(StringComparer.Ordinal);
                foreach(var member in all.EnumerateArray())
                    if(member.ValueKind!=JsonValueKind.String||member.GetString() is not { } name||!actual.Add(name))return null;
                if(!actual.SetEquals(expected.Value))return null;
            }
        }
        return effective;
    }

    // Explicit local snapshot, never a /delay test, health check or PUT.
    // Both group reads share one bounded deadline and use the owned loopback
    // client. Query only two groups, not every leaf and its delay history.
    internal async Task<string?> ReadDefaultAutomaticMemberAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (_defaultAutomaticExit is not { } expected) return null;
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(3));
        try
        {
            using var selector = await ReadGroupAsync("DEFAULT").ConfigureAwait(false);
            if (selector is null || !expected.MatchesDefault(selector.RootElement)) return null;
            deadline.Token.ThrowIfCancellationRequested();
            using var members = await ReadGroupAsync(expected.Group).ConfigureAwait(false);
            deadline.Token.ThrowIfCancellationRequested();
            var result = members is null ? null : expected.ReadMember(members.RootElement);
            deadline.Token.ThrowIfCancellationRequested();
            return result;
        }
        catch (Exception ex) when (ex is HttpRequestException or JsonException or IOException or ObjectDisposedException or OperationCanceledException)
        {
            token.ThrowIfCancellationRequested();
            return null;
        }

        async Task<JsonDocument?> ReadGroupAsync(string group)
        {
            using var response = await _client.GetAsync("proxies/" + Uri.EscapeDataString(group),
                HttpCompletionOption.ResponseHeadersRead, deadline.Token).ConfigureAwait(false);
            if (response.StatusCode != HttpStatusCode.OK) return null;
            const int maxBytes = 4 * 1024 * 1024; // oversized data is unknown, never truncated
            await response.Content.LoadIntoBufferAsync(maxBytes, deadline.Token).ConfigureAwait(false);
            return JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync(deadline.Token).ConfigureAwait(false),
                new JsonDocumentOptions { AllowDuplicateProperties = false, MaxDepth = 24 });
        }
    }

    public async Task DisableTunAsync(CancellationToken cancellationToken)
    {
        using var response = await _client.PatchAsync("configs",
            new StringContent("{\"tun\":{\"enable\":false}}", Encoding.UTF8, "application/json"), cancellationToken).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
    }

    public async Task<IPAddress[]> ResolveHostAsync(string host, CancellationToken cancellationToken)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(5));
        var families = await Task.WhenAll(QueryAsync("A", 1), QueryAsync("AAAA", 28)).ConfigureAwait(false);
        cancellationToken.ThrowIfCancellationRequested();
        var addresses = families.SelectMany(value => value).Distinct().ToArray();
        if (addresses.Length == 0) throw new HttpRequestException(L.T("核心 DNS 没有返回可用地址，请检查网络或节点"));
        return addresses;

        async Task<IPAddress[]> QueryAsync(string type, int code)
        {
            try
            {
                using var response = await _client.GetAsync($"dns/query?name={Uri.EscapeDataString(host)}&type={type}",
                    HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
                response.EnsureSuccessStatusCode();
                await response.Content.LoadIntoBufferAsync(65_536, timeout.Token).ConfigureAwait(false);
                using var json = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync(timeout.Token).ConfigureAwait(false));
                var root = json.RootElement;
                if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("Status", out var status) ||
                    status.ValueKind != JsonValueKind.Number || !status.TryGetInt32(out var statusCode) || statusCode != 0 ||
                    !root.TryGetProperty("Answer", out var answer) || answer.ValueKind != JsonValueKind.Array) return [];
                if (answer.GetArrayLength() > 64) return [];
                var values = new List<IPAddress>();
                foreach (var item in answer.EnumerateArray())
                    if (item.ValueKind == JsonValueKind.Object && item.TryGetProperty("type", out var recordType) &&
                        recordType.ValueKind == JsonValueKind.Number && recordType.TryGetInt32(out var recordCode) && recordCode == code &&
                        item.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.String && IPAddress.TryParse(data.GetString(), out var ip) &&
                        ip.AddressFamily == (code == 1 ? System.Net.Sockets.AddressFamily.InterNetwork : System.Net.Sockets.AddressFamily.InterNetworkV6))
                        values.Add(ip);
                return values.ToArray();
            }
            catch (Exception error) when (error is HttpRequestException or JsonException or OperationCanceledException or ObjectDisposedException)
            {
                return []; // The other address family may still succeed; never fall back to OS DNS.
            }
        }
    }

    public async Task<int?> ProbeNodeAsync(string nodeName, CancellationToken cancellationToken)
    {
        // The core stores alive state per URL. Use the same expected status as
        // automatic health checks so a manual probe cannot mark a non-204 exit
        // alive for that group. The pinned /delay response is still latency,
        // not independent proof of the upstream status.
        var path = $"proxies/{Uri.EscapeDataString(nodeName)}/delay?timeout=5000&url={Uri.EscapeDataString(MihomoConfigBuilder.NodeHealthCheckUrl)}&expected={MihomoConfigBuilder.NodeHealthExpectedStatus}";
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(7));
        // Per-request client timeout is bounded by this operation's token, never by a retry loop.
        using var response = await _client.GetAsync(path, timeout.Token).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode) return null;
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync(timeout.Token).ConfigureAwait(false));
        return json.RootElement.ValueKind == JsonValueKind.Object &&
            json.RootElement.TryGetProperty("delay", out var delay) && delay.ValueKind == JsonValueKind.Number &&
            delay.TryGetInt32(out var value) &&
            value is > 0 and <= 10_000 ? value : null;
    }

    public void Dispose() => _client.Dispose();

    public async Task<(long Down, long Up)> ReadTrafficAsync(CancellationToken token)
    {
        var frame = await ReadTrafficFrameAsync(token).ConfigureAwait(false);
        return (frame.Down, frame.Up);
    }

    public async Task<TrafficRateFrame> ReadTrafficFrameAsync(CancellationToken token)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeout.CancelAfter(TimeSpan.FromSeconds(3));
        using var response = await _client.GetAsync("traffic", HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        await using var stream = await response.Content.ReadAsStreamAsync(timeout.Token).ConfigureAwait(false);
        var buffer = new byte[4096];
        var size = 0;
        while (size < buffer.Length)
        {
            var count = await stream.ReadAsync(buffer.AsMemory(size), timeout.Token).ConfigureAwait(false);
            if (count == 0) break;
            var newline = Array.IndexOf(buffer, (byte)'\n', size, count);
            if (newline >= 0) { size = newline; break; }
            size += count;
            if (size == buffer.Length) throw new IOException("Traffic sample is too large.");
        }
        using var json = JsonDocument.Parse(buffer.AsMemory(0, size));
        if (json.RootElement.ValueKind != JsonValueKind.Object ||
            !TryCounter(json.RootElement, "down", out var down) || !TryCounter(json.RootElement, "up", out var up))
            throw new IOException("Invalid traffic sample.");
        var totals = TryUniqueCounter(json.RootElement, "downTotal", out var downTotal) &&
            TryUniqueCounter(json.RootElement, "upTotal", out var upTotal)
            ? new EngineTrafficTotals(downTotal, upTotal) : null;
        return new(down, up, totals);

        // Optional cumulative fields are one complete nonnegative pair. Missing,
        // malformed or repeated fields do not turn into observed zero.
        static bool TryUniqueCounter(JsonElement frame, string key, out long counter)
        {
            counter = 0;
            int matches = 0;
            foreach (var property in frame.EnumerateObject())
            {
                if (!property.NameEquals(key)) continue;
                if (++matches != 1 || property.Value.ValueKind != JsonValueKind.Number ||
                    !property.Value.TryGetInt64(out counter) || counter < 0) return false;
            }
            return matches == 1;
        }

        static bool TryCounter(JsonElement frame, string key, out long counter)
        {
            counter = 0;
            return frame.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.Number &&
                value.TryGetInt64(out counter) && counter >= 0;
        }
    }
}
