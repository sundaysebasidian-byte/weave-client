using System.Globalization;
using System.Net;
using System.Net.Http;

namespace Weave.Windows.Core;

// Read-only observation from the existing successful root subscription GET.
// No raw header, source URL, credentials, or new requests are retained.
// Absent or malformed data is unknown, not zero; 0 expiry does not mean forever.
internal sealed record ProviderUsageObservation(long? UploadBytes, long? DownloadBytes,
    long? TotalBytes, DateTimeOffset? ExpiresAtUtc, DateTimeOffset ReceivedAtUtc)
{
    internal ulong? UsedBytes => UploadBytes is { } up && DownloadBytes is { } down ? (ulong)up + (ulong)down : null;
    internal ulong? RemainingBytes => UsedBytes is { } used && TotalBytes is > 0 and { } total
        ? used >= (ulong)total ? 0UL : (ulong)total - used : null;

    internal static ProviderUsageObservation? FromResponse(HttpResponseMessage response, DateTimeOffset receivedAt)
    {
        if (!response.IsSuccessStatusCode || response.StatusCode == HttpStatusCode.PartialContent ||
            !response.Headers.NonValidated.TryGetValues("subscription-userinfo", out var headerValues))
            return null;
        // Never merge two conflicting field sets returned by proxies/providers.
        var values = headerValues.Take(2).ToArray();
        return values is [var value] ? Parse(value, receivedAt) : null;
    }

    internal static ProviderUsageObservation? Parse(string? header, DateTimeOffset receivedAt)
    {
        if (header is null || header.Length is < 1 or > 512 || header.Any(char.IsControl)) return null;
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        long? up = null, down = null, total = null;
        DateTimeOffset? expiry = null;
        foreach (var part in header.Split(';', ','))
        {
            var at = part.IndexOf('=');
            if (at <= 0) continue;
            var key = part[..at].Trim().ToLowerInvariant();
            if (key is not ("upload" or "download" or "total" or "expire")) continue;
            if (!seen.Add(key)) return null;
            var amount = ParseAmount(part[(at + 1)..]);
            switch (key)
            {
                case "upload": up = amount; break;
                case "download": down = amount; break;
                case "total": total = amount; break;
                case "expire":
                    if (amount is > 0 and <= 253402300799L)
                        expiry = DateTimeOffset.FromUnixTimeSeconds(amount.Value);
                    break;
            }
        }
        // A lone upload or download must not look like complete total usage.
        // A zero total never asserts a limitless quota.
        if ((up is null || down is null) && expiry is null) return null;
        return new(up, down, total, expiry, receivedAt.ToUniversalTime());
    }

    internal static long? ParseAmount(string raw)
    {
        var value = raw.Trim();
        if (value.Length == 0) return null;
        // A bounded ASCII decimal/exponent input, without grouping, locale
        // coercion, whitespace mid-token, negative values or partial parses.
        int i = 0, digits = 0;
        if (value[i] == '+' && ++i == value.Length) return null;
        while (i < value.Length && value[i] is >= '0' and <= '9') { i++; digits++; }
        if (i < value.Length && value[i] == '.')
        {
            i++;
            while (i < value.Length && value[i] is >= '0' and <= '9') { i++; digits++; }
        }
        if (digits == 0) return null;
        if (i < value.Length && value[i] is 'e' or 'E')
        {
            i++;
            if (i < value.Length && value[i] is '+' or '-') i++;
            var start = i;
            while (i < value.Length && value[i] is >= '0' and <= '9') i++;
            if (i == start) return null;
        }
        if (i != value.Length ||
            !decimal.TryParse(value, NumberStyles.Float, CultureInfo.InvariantCulture, out var amount) || amount < 0 ||
            decimal.Truncate(amount) > long.MaxValue)
            return null;
        return (long)decimal.Truncate(amount);
    }
}

// A successful accepted GET can explicitly report no usable usage data.
// No Source string is copied into the observation; SubscriptionRecord owns it.
internal sealed record ProviderUsageRead(DateTimeOffset ReceivedAtUtc, ProviderUsageObservation? Observation)
{
    internal static ProviderUsageRead Capture(HttpResponseMessage response, DateTimeOffset when) =>
        new(when.ToUniversalTime(), ProviderUsageObservation.FromResponse(response, when));

    internal string Caption(bool english)
    {
        static string At(DateTimeOffset date)
        {
            // DateTimeOffset.ToLocalTime can silently clamp an extreme valid
            // UTC timestamp outside the local calendar. Preserve its actual
            // instant rather than showing a different expiry.
            var local = date.ToLocalTime();
            return local.ToUniversalTime() == date.ToUniversalTime()
                ? local.ToString("yyyy-MM-dd HH:mm zzz", CultureInfo.InvariantCulture)
                : date.ToUniversalTime().ToString("yyyy-MM-dd HH:mm:ss 'UTC'", CultureInfo.InvariantCulture);
        }
        if (Observation is not { } data)
            return english ? $"Provider quota not reported · {At(ReceivedAtUtc)}"
                : $"服务商未提供可用流量额度 · {At(ReceivedAtUtc)}";
        var used = data.UsedBytes is { } u ? Volume(u) : "—";
        var total = data.TotalBytes is > 0 and { } t ? Volume((ulong)t) : "—";
        var expires = data.ExpiresAtUtc is { } end ? At(end) : "—";
        return english
            ? $"Provider (this run): used {used} / limit {total} · expires {expires} · reported {At(ReceivedAtUtc)}"
            : $"服务商（本次运行）：已用 {used} / 额度 {total} · 到期 {expires} · 报告于 {At(ReceivedAtUtc)}";
    }

    internal string Description(bool english)
    {
        var intro = english
            ? "Provider-reported subscription quota from the last accepted response this run. Not device traffic. No extra request; not saved."
            : "本次运行最近一次已接受响应中服务商报告的订阅额度，不是本机流量。无额外请求，不保存。";
        if (Observation is not { } data) return intro + "\n" + Caption(english);
        static string Exact(ulong? bytes) => bytes is { } b ? b.ToString("N0", CultureInfo.InvariantCulture) + " B" : "—";
        var up = Exact(data.UploadBytes is { } u ? (ulong)u : null);
        var down = Exact(data.DownloadBytes is { } d ? (ulong)d : null);
        var used = Exact(data.UsedBytes);
        var limit = Exact(data.TotalBytes is > 0 and { } t ? (ulong)t : null);
        var remaining = Exact(data.RemainingBytes);
        return intro + "\n" + Caption(english) + "\n" + (english
            ? $"Upload {up}; download {down}; used {used}; limit {limit}; remaining {remaining}"
            : $"上传 {up}；下载 {down}；已用 {used}；额度 {limit}；剩余 {remaining}");
    }

    private static string Volume(ulong bytes)
    {
        // Exact integer bytes stay in the tooltip. Do not cast the unsigned
        // sum to long or make a fractional sub-KB total appear as zero.
        string[] units = ["B", "KB", "MB", "GB", "TB", "PB", "EB"];
        decimal value = bytes;
        int index = 0;
        while (value >= 1024m && index < units.Length - 1) { value /= 1024m; index++; }
        return value.ToString(index == 0 ? "F0" : "F2", CultureInfo.InvariantCulture) + " " + units[index];
    }
}
