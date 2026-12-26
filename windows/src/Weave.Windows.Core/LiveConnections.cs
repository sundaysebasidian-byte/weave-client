using System.Net;
using System.Text.Json;

namespace Weave.Windows.Core;

internal enum LiveConnectionProtocol { All, Tcp, Udp, Unknown }

public sealed record LiveConnection(Guid Id, string Host, string Network, string Rule, long Download, long Upload,
    [property: System.Text.Json.Serialization.JsonIgnore(Condition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull)]
    byte? CounterMask = null)
{
    // Bit 0 = measured download, bit 1 = measured upload. Old services encode
    // absent/invalid as zero, so only a positive legacy counter is unambiguous.
    internal long? MeasuredDownload => CounterMask is byte mask ? ((mask & 1) != 0 ? Download : null) : Download > 0 ? Download : null;
    internal long? MeasuredUpload => CounterMask is byte mask ? ((mask & 2) != 0 ? Upload : null) : Upload > 0 ? Upload : null;
    internal bool CounterMaskIsValid => CounterMask is not byte mask ||
        (mask <= 3 && ((mask & 1) != 0 || Download == 0) && ((mask & 2) != 0 || Upload == 0));

    // The broker wire deliberately normalizes unsupported or missing transport to the empty value.
    // Unknown is not a claim about an unsupported protocol, destination or route.
    internal bool MatchesInspectorProtocol(LiveConnectionProtocol protocol) => protocol switch
    {
        LiveConnectionProtocol.All => true,
        LiveConnectionProtocol.Tcp => Network == "TCP",
        LiveConnectionProtocol.Udp => Network == "UDP",
        LiveConnectionProtocol.Unknown => Network.Length == 0,
        _ => false,
    };

    // Match only labels already shown in the inspector; never consult controller metadata, UUIDs or byte counters.
    public bool MatchesInspectorFilter(string query)
    {
        string term = query.Trim();
        return term.Length == 0 || Host.Contains(term, StringComparison.OrdinalIgnoreCase) ||
            Network.Contains(term, StringComparison.OrdinalIgnoreCase) || Rule.Contains(term, StringComparison.OrdinalIgnoreCase);
    }
}
public sealed record EngineTrafficTotals(long Download, long Upload);
public sealed record ConnectionSnapshot(int Total, LiveConnection[] Rows,
    [property: System.Text.Json.Serialization.JsonIgnore(Condition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull)]
    EngineTrafficTotals? Totals = null,
    [property: System.Text.Json.Serialization.JsonIgnore(Condition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull)]
    ActiveAppTraffic? Apps = null)
{
    internal ConnectionSnapshot ForRequest(BrokerConnections request) => this with
    {
        Totals = request.IncludeTotals == true ? Totals : null,
        Apps = request.IncludeApps == true ? Apps : null,
        Rows = request.IncludeRowCounterQuality == true || Rows.All(row => row.CounterMask is null)
            ? Rows : Rows.Select(row => row with { CounterMask = null }).ToArray(),
    };
}

public sealed partial class MihomoController
{
    // Display only a bounded summary. Never export/process source IPs, executable paths,
    // request URLs/headers, configuration or credentials from the raw controller payload.
    internal const int ConnectionRows = 100;
    private readonly object _connectionsGate = new();
    private HashSet<Guid> _listedConnections = [];
    private long _listRevision;

    public async Task<ConnectionSnapshot> ListConnectionsAsync(CancellationToken token, bool includeApps = false)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(4));
        long revision;
        lock (_connectionsGate)
        {
            revision = ++_listRevision;
            _listedConnections.Clear();
        }
        using var response = await _client.GetAsync("connections", HttpCompletionOption.ResponseHeadersRead, deadline.Token).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        await response.Content.LoadIntoBufferAsync(4 * 1024 * 1024, deadline.Token).ConfigureAwait(false);
        await using var content = await response.Content.ReadAsStreamAsync(deadline.Token).ConfigureAwait(false);
        using var json = await JsonDocument.ParseAsync(content, new() { MaxDepth = 24 }, deadline.Token).ConfigureAwait(false);
        if (json.RootElement.ValueKind != JsonValueKind.Object || !json.RootElement.TryGetProperty("connections", out var entries) || entries.ValueKind is not (JsonValueKind.Array or JsonValueKind.Null))
            throw new InvalidDataException("Invalid connection list.");
        var rows = new List<LiveConnection>();
        var apps = includeApps ? new ActiveAppSample(_proxyTrafficLeaves) : null;
        var presented = new HashSet<Guid>();
        var total = 0;
        if (entries.ValueKind == JsonValueKind.Array)
        {
            total = entries.GetArrayLength();
            foreach (var entry in entries.EnumerateArray())
            {
                if (entry.ValueKind != JsonValueKind.Object ||
                    !Guid.TryParseExact(Text(entry, "id"), "D", out var id) || id == Guid.Empty ||
                    !entry.TryGetProperty("metadata", out var meta) || meta.ValueKind != JsonValueKind.Object ||
                    !presented.Add(id)) continue;
                var downBytes = Counter(entry, "download");
                var upBytes = Counter(entry, "upload");
                apps?.Add(entry, meta, downBytes, upBytes);
                var host = Text(meta, "host");
                if (Uri.CheckHostName(host) == UriHostNameType.Unknown || host is null or { Length: > 253 })
                    host = IPAddress.TryParse(Text(meta, "destinationIP"), out var ip) ? ip.ToString() : "";
                rows.Add(new(id, host, Text(meta, "network")?.ToLowerInvariant() switch { "tcp" => "TCP", "udp" => "UDP", _ => "" },
                    Label(Text(entry, "rule")), downBytes ?? 0, upBytes ?? 0, (byte)((downBytes.HasValue ? 1 : 0) | (upBytes.HasValue ? 2 : 0))));
                if (rows.Count == ConnectionRows) break;
            }
        }
        lock (_connectionsGate) if (revision == _listRevision) _listedConnections = presented;
        var root = json.RootElement;
        var totals = Counter(root, "downloadTotal") is long down && Counter(root, "uploadTotal") is long up
            ? new EngineTrafficTotals(down, up) : null;
        return new(total, rows.ToArray(), totals, apps?.Finish());

        // Missing/invalid is unknown, not zero. Never infer the lifetime totals from just the visible active rows.
        static long? Counter(JsonElement item, string key) => item.TryGetProperty(key, out var v) &&
            v.ValueKind == JsonValueKind.Number && v.TryGetInt64(out var count) && count >= 0 ? count : null;

        static string? Text(JsonElement item, string key) => item.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;

        static string Label(string? value) => value is { Length: > 0 and <= 48 } && value.All(c => char.IsAsciiLetterOrDigit(c) || c == '-') ? value : "";
    }

    public async Task CloseConnectionAsync(Guid id, CancellationToken token)
    {
        lock (_connectionsGate)
            if (!_listedConnections.Remove(id)) throw new InvalidDataException("Refresh the session connections first.");
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(4));
        using var response = await _client.DeleteAsync($"connections/{id:D}", deadline.Token).ConfigureAwait(false);
        if (response.StatusCode != HttpStatusCode.NotFound) response.EnsureSuccessStatusCode();
    }
}
