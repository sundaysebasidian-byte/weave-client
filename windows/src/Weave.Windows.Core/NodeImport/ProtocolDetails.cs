using System.Text;

namespace Weave.Windows.Core;

// Protocol details that several source formats have in common.
internal static class ShadowsocksDetails
{
    internal static void Credentials(NodeBuilder node, string? cipher, string? password)
    {
        if (string.IsNullOrWhiteSpace(cipher)) throw NodeBuilder.Reject(SkipReason.Incomplete);
        var method = Cipher(cipher);
        node["cipher"] = method;
        if (method == "none") node["password"] = password.NullIfBlank() ?? "none";
        else node.Require("password", password);
    }

    internal static string Cipher(string value) => value.Trim().ToLowerInvariant() switch
    {
        "chacha20-poly1305" or "aead_chacha20_poly1305" => "chacha20-ietf-poly1305",
        "xchacha20-poly1305" => "xchacha20-ietf-poly1305",
        "aead_aes_128_gcm" => "aes-128-gcm",
        "aead_aes_256_gcm" => "aes-256-gcm",
        "plain" or "dummy" => "none",
        var name => name,
    };

    /// <summary>SIP003 <c>name;key=value;flag</c>. A backslash escapes the next character.</summary>
    internal static void Plugin(NodeBuilder node, string specification) =>
        Plugin(node, specification.Before(';'), specification.After(';'));

    internal static void Plugin(NodeBuilder node, string plugin, string options)
    {
        var name = plugin.Trim().ToLowerInvariant();
        if (TlsSettings.IsOff(name)) return;
        var values = PluginOptions(options);
        switch (name)
        {
            case "obfs-local" or "simple-obfs" or "obfs":
                node["plugin"] = "obfs";
                node["plugin-opts"] = new Dictionary<string, object?>
                    { ["mode"] = values.Text("obfs", "mode") ?? "http", ["host"] = values.Text("obfs-host", "host") };
                break;
            case "v2ray-plugin" or "xray-plugin" or "gost-plugin":
                // Without a mode the plugin uses WebSocket; QUIC and gRPC have no counterpart in the core.
                if (values.Text("mode", "obfs") is not (null or "websocket" or "ws")) throw NodeBuilder.Reject(SkipReason.Option);
                node["plugin"] = name == "gost-plugin" ? name : "v2ray-plugin";
                node["plugin-opts"] = new Dictionary<string, object?>
                {
                    ["mode"] = "websocket", ["host"] = values.Text("host", "obfs-host"), ["path"] = values.Text("path"),
                    ["tls"] = values.Flag("tls") ? true : null,
                    // Multiplexing is on unless the provider turned it off.
                    ["mux"] = values.Text("mux") is { } mux ? mux is not ("0" or "false") : null,
                };
                break;
            case "shadow-tls" or "shadowtls":
                ShadowTls(node, values.Text("host", "sni"), values.Text("password", "passwd"), values.Int("version") ??
                    (values.ContainsKey("v3") ? 3 : values.ContainsKey("v2") ? 2 : values.ContainsKey("v1") ? 1 : null));
                break;
            case "kcptun":
                node["plugin"] = "kcptun";
                node["plugin-opts"] = values.ToDictionary(pair => pair.Key, pair => ImportValues.AsInt((string)pair.Value!) ?? pair.Value);
                break;
            default: throw NodeBuilder.Reject(SkipReason.Option);
        }
    }

    internal static void ShadowTls(NodeBuilder node, string? host, string? password, int? version, TlsSettings? tls = null)
    {
        if (string.IsNullOrWhiteSpace(host)) throw NodeBuilder.Reject(SkipReason.Incomplete);
        node["plugin"] = "shadow-tls";
        node["client-fingerprint"] = tls?.Options()["client-fingerprint"] ?? TlsSettings.DefaultBrowser;
        node["plugin-opts"] = new Dictionary<string, object?>
        {
            ["host"] = host, ["password"] = password, ["version"] = version ?? 2, ["alpn"] = tls?.Alpn,
            ["skip-cert-verify"] = tls?.Insecure == true ? true : null,
        };
    }

    private static Dictionary<string, object?> PluginOptions(string text)
    {
        var result = new Dictionary<string, object?>(StringComparer.Ordinal);
        var part = new StringBuilder();
        string? key = null;
        for (var index = 0; index < text.Length; index++)
        {
            var character = text[index];
            if (character == '\\') { if (++index < text.Length) part.Append(text[index]); }
            else if (character == ';') Finish();
            else if (character == '=' && key is null) { key = part.ToString(); part.Clear(); }
            else part.Append(character);
        }
        Finish();
        return result;

        void Finish()
        {
            var name = key ?? part.ToString();
            if (!string.IsNullOrWhiteSpace(name)) result[name.Trim()] = key is null ? "true" : part.ToString();
            part.Clear();
            key = null;
        }
    }
}

internal static class HysteriaDetails
{
    // Hysteria 1 needs both sides' bandwidth. These are the values of its own client template.
    internal const string DefaultUp = "10", DefaultDown = "50";

    internal static void Obfs(NodeBuilder node, string? type, string? password)
    {
        // Some panels only send the password; there was a single disguise for years.
        var name = TlsSettings.IsOff(type) ? type is null && password is not null ? "salamander" : null : type!.ToLowerInvariant();
        if (name is null) return;
        node["obfs"] = name;
        node.Require("obfs-password", password);
    }
}

internal sealed record WireGuardPeer(string? Server, int? Port, string? PublicKey, string? PresharedKey = null,
    List<int>? Reserved = null, List<string>? Allowed = null, int? KeepAlive = null);

internal static class WireGuardDetails
{
    internal static NodeBuilder Node(string name, string? privateKey, List<string> addresses, IReadOnlyList<WireGuardPeer> peers,
        int? mtu = null, List<string>? dns = null, Fields? amnezia = null)
    {
        var node = new NodeBuilder(name, CoreProtocol.WireGuard);
        node.Endpoint(peers.FirstOrDefault()?.Server, peers.FirstOrDefault()?.Port);
        node.Require("private-key", privateKey);
        var local = addresses.Select(address => address.Trim().TrimStart('[').TrimEnd(']')).ToList();
        var ipv4 = local.FirstOrDefault(address => !address.Contains(':'));
        var ipv6 = local.FirstOrDefault(address => address.Contains(':'));
        if (ipv4 is null && ipv6 is null) throw NodeBuilder.Reject(SkipReason.Incomplete);
        node["ip"] = ipv4;
        node["ipv6"] = ipv6;
        node["mtu"] = mtu;
        node["persistent-keepalive"] = peers.Select(peer => peer.KeepAlive).FirstOrDefault(value => value is not null);
        var rows = peers.Select(Peer).ToList();
        if (rows.Count == 1)
        {
            foreach (var (key, value) in rows[0]) if (key is not ("server" or "port")) node[key] = value;
        }
        else
        {
            node.Remove("server");
            node.Remove("port");
            foreach (var row in rows) if (row["allowed-ips"] is not List<string> { Count: > 0 }) row["allowed-ips"] = new List<string> { "0.0.0.0/0", "::/0" };
            node["peers"] = rows;
        }
        // Resolvers inside the tunnel only matter when names are resolved there.
        var resolvers = (dns ?? []).Where(address => System.Net.IPAddress.TryParse(address, out _)).ToList();
        if (resolvers.Count > 0)
        {
            node["remote-dns-resolve"] = true;
            node["dns"] = resolvers;
        }
        node["amnezia-wg-option"] = amnezia;
        return node;
    }

    private static Dictionary<string, object?> Peer(WireGuardPeer peer)
    {
        var host = peer.Server?.Trim().TrimStart('[').TrimEnd(']').Trim();
        if (string.IsNullOrEmpty(host) || peer.Port is not (>= 1 and <= 65535) || string.IsNullOrWhiteSpace(peer.PublicKey))
            throw NodeBuilder.Reject(SkipReason.Incomplete);
        return new()
        {
            ["server"] = host, ["port"] = peer.Port, ["public-key"] = peer.PublicKey, ["pre-shared-key"] = peer.PresharedKey,
            ["reserved"] = peer.Reserved, ["allowed-ips"] = peer.Allowed,
        };
    }

    /// <summary>Cloudflare WARP's client id: <c>1,2,3</c>, <c>[1,2,3]</c> or Base64 of the three bytes.</summary>
    internal static List<int> Reserved(object? value)
    {
        IEnumerable<int?> numbers = value switch
        {
            List<object?> list => list.Select(item => ImportValues.AsInt(ImportValues.AsText(item))),
            string text when text.Contains(',') => text.Trim().TrimStart('[').TrimEnd(']').Split(',').Select(ImportValues.AsInt),
            string text => (ImportValues.DecodeBytes(text) ?? []).Select(octet => (int?)octet),
            _ => [],
        };
        var result = numbers.ToList();
        return result.Count == 3 && result.All(number => number is >= 0 and <= 255) ? result.Select(number => number!.Value).ToList() : [];
    }

    private static readonly string[] AmneziaNumbers = ["jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "itime"];
    private static readonly string[] AmneziaTexts = ["h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5", "j1", "j2", "j3"];

    /// <param name="values">Keys in lower case.</param>
    internal static Fields Amnezia(Fields values)
    {
        var result = new Dictionary<string, object?>();
        foreach (var key in AmneziaNumbers) if (values.Int(key) is { } number) result[key] = number;
        foreach (var key in AmneziaTexts) if (values.Text(key) is { } text) result[key] = text;
        return result;
    }
}

internal static class V2RayDetails
{
    internal static void VmessUser(NodeBuilder node, string? uuid, int? alterId, string? cipher)
    {
        node.Require("uuid", uuid);
        // The core requires both fields even when the source format makes them optional.
        node["alterId"] = alterId ?? 0;
        var name = (cipher?.Trim().ToLowerInvariant() ?? "").Replace("-ietf-", "-");
        // Unknown spellings fall back to automatic selection, which every VMess server accepts.
        node["cipher"] = name is "none" or "zero" or "aes-128-cfb" or "aes-128-gcm" or "chacha20-poly1305" ? name : "auto";
    }

    internal static string? Flow(string? value) => TlsSettings.IsOff(value?.Trim()) ? null : value!.Trim().ToLowerInvariant();

    internal static string? PacketEncoding(string? value) => value?.ToLowerInvariant() switch
    {
        "xudp" => "xudp",
        "packet" or "packetaddr" => "packetaddr",
        _ => null,
    };
}
