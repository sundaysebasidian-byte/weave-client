namespace Weave.Windows.Core;

/// <summary>TLS of one node, independent of the format it came from. The only code that writes core TLS keys.</summary>
internal sealed record TlsSettings
{
    internal const string DefaultBrowser = "chrome";
    private static readonly string[] Browsers = ["chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "randomized", "random"];

    internal string? ServerName { get; init; }
    internal List<string> Alpn { get; init; } = [];
    internal bool Insecure { get; init; }
    internal string? ClientFingerprint { get; init; }
    /// <summary>SHA-256 of the server certificate, as hex or Base64.</summary>
    internal string? CertificatePin { get; init; }
    internal (string PublicKey, string? ShortId)? Reality { get; init; }
    internal string? Ech { get; init; }
    internal string? ClientCertificate { get; init; }
    internal string? ClientKey { get; init; }

    internal void ApplyTo(NodeBuilder node)
    {
        if (Reality is not null && !node.Protocol.Reality) throw NodeBuilder.Reject(SkipReason.Option);
        if (node.Protocol.OptionalTls) node["tls"] = true;
        if (node.Protocol.ServerNameKey is { } key) node[key] = ServerName;
        foreach (var (name, value) in Options())
            if (name != "client-fingerprint" || node.Protocol.ClientFingerprint) node[name] = value;
    }

    /// <summary>Everything except the switch and the server name, whose spelling depends on the protocol.</summary>
    internal Dictionary<string, object?> Options() => new()
    {
        ["alpn"] = Alpn,
        ["skip-cert-verify"] = Insecure ? true : null,
        ["fingerprint"] = Pin(),
        ["client-fingerprint"] = Browser(),
        ["certificate"] = ClientCertificate,
        ["private-key"] = ClientKey,
        ["reality-opts"] = Reality is { } reality ? new Dictionary<string, object?>
        {
            ["public-key"] = reality.PublicKey.Trim().TrimEnd('=').Replace('+', '-').Replace('/', '_'),
            ["short-id"] = reality.ShortId,
        } : null,
        ["ech-opts"] = EchOptions(),
    };

    private string? Browser()
    {
        var asked = ClientFingerprint?.Trim().ToLowerInvariant() ?? "";
        // REALITY handshakes are impossible without a uTLS fingerprint.
        if (asked is "" or "none") return Reality is null ? null : DefaultBrowser;
        if (Browsers.Contains(asked)) return asked;
        // Names such as hellochrome_120 exist only in other cores.
        return Browsers.FirstOrDefault(asked.Contains) ?? DefaultBrowser;
    }

    private string? Pin()
    {
        if (CertificatePin is null) return null;
        var pin = CertificatePin.Before(',').Trim();
        var hex = pin.Replace(":", "");
        if (hex.Length == 64 && hex.All(char.IsAsciiHexDigit)) return hex.ToLowerInvariant();
        if (ImportValues.DecodeBytes(pin) is { Length: 32 } bytes) return Convert.ToHexString(bytes).ToLowerInvariant();
        // Without the pin the normal certificate check still applies, unless that is off as well.
        return Insecure ? throw NodeBuilder.Reject(SkipReason.Option) : null;
    }

    private Dictionary<string, object?>? EchOptions()
    {
        if (Ech?.Trim() is not { Length: > 0 } value) return null;
        if (ImportValues.DecodeBytes(value) is not null) return new() { ["enable"] = true, ["config"] = value };
        // Xray also accepts "name+https://resolver"; the core asks its own resolver for that name.
        var name = value.Contains('+') ? value.Before('+') : null;
        return new() { ["enable"] = true, ["query-server-name"] = name is null || name.Contains("://") ? null : name };
    }

    /// <summary><c>security</c>, <c>encryption</c> and similar fields all use the same words for "no".</summary>
    internal static bool IsOff(string? value) => string.IsNullOrWhiteSpace(value) || value == "0" ||
        value.Equals("none", StringComparison.OrdinalIgnoreCase) || value.Equals("false", StringComparison.OrdinalIgnoreCase);
}
