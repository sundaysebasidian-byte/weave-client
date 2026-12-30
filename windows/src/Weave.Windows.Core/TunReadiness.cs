using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.Json;

namespace Weave.Windows.Core;

/// <summary>Startup evidence about the owned TUN's IPv6 address, not live or public Internet reachability.</summary>
public enum TunIpv6Readiness { Unknown, NotRequested, NotConfigured, AddressReady }

// A controller can describe a configured IPv6 address before the adapter is ready.
internal enum TunCoreIpv6Configuration { NotRequested, Suppressed, Configured }

internal sealed record TunUnicast(IPAddress Address, int PrefixLength, DuplicateAddressDetectionState DadState);
internal sealed record TunAdapter(string Id, string Name, OperationalStatus Status, int? Ipv4Index, int? Ipv6Index, IReadOnlyList<TunUnicast> Addresses);

internal sealed record TunAdapterIdentity(string Id, int Ipv4Index, int? Ipv6Index);

internal static class TunReadiness
{
    // Mihomo v1.19.30 derives the TUN's IPv4 host from dns.fake-ip-range, with /30.
    // Its effective config omits inet6-address when the system IPv6 check disables it.
    private static IPAddress Ipv4(TunAddressSpace space) => IPAddress.Parse(space.FakeIpv4Range.Split('/')[0]);
    private static IPAddress? Ipv6(TunAddressSpace space) => space.Ipv6Address.Length == 0 ? null : IPAddress.Parse(space.Ipv6Address.Split('/')[0]);

    private static bool ExactPrefix(JsonElement array, IPAddress address, int prefix) =>
        array.ValueKind == JsonValueKind.Array && array.GetArrayLength() == 1 &&
        array[0].ValueKind == JsonValueKind.String && array[0].GetString() == $"{address}/{prefix}";

    private static bool UniqueProperties(JsonElement value) => value.EnumerateObject()
        .Select(item => item.Name).Distinct(StringComparer.Ordinal).Count() == value.EnumerateObject().Count();

    private static bool True(JsonElement obj, string name) => obj.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.True;

    internal static TunCoreIpv6Configuration? EffectiveConfiguration(RuntimeBundle bundle, JsonElement root)
    {
        if (bundle.TunAddresses is not { } expected || root.ValueKind != JsonValueKind.Object || !UniqueProperties(root) ||
            !root.TryGetProperty("tun", out var tun) || tun.ValueKind != JsonValueKind.Object || !UniqueProperties(tun) ||
            !tun.TryGetProperty("enable", out var enable) || enable.ValueKind != JsonValueKind.True ||
            !tun.TryGetProperty("device", out var device) || device.ValueKind != JsonValueKind.String ||
            !string.Equals(device.GetString(), bundle.TunDevice, StringComparison.OrdinalIgnoreCase) ||
            !tun.TryGetProperty("stack", out var stack) || stack.ValueKind != JsonValueKind.String || stack.GetString() != "Mixed" ||
            !True(tun, "auto-route") || !True(tun, "auto-detect-interface") || !True(tun, "strict-route") ||
            !tun.TryGetProperty("inet4-address", out var v4) || !ExactPrefix(v4, Ipv4(expected), 30) ||
            !root.TryGetProperty("ipv6", out var ipv6Flag))
            return null;
        var v6 = Ipv6(expected);
        if (ipv6Flag.ValueKind != (v6 is null ? JsonValueKind.False : JsonValueKind.True)) return null;
        if (!tun.TryGetProperty("inet6-address", out var actualV6))
            return v6 is null ? TunCoreIpv6Configuration.NotRequested : TunCoreIpv6Configuration.Suppressed;
        return v6 is not null && ExactPrefix(actualV6, v6, 126) ? TunCoreIpv6Configuration.Configured : null;
    }

    // Observe only the exact adapter name. No OS calls under an app lock, no new routes or traffic.
    private static NetworkInterface[] NamedAdapters(RuntimeBundle bundle) => NetworkInterface.GetAllNetworkInterfaces()
        .Where(adapter => adapter.Name.Equals(bundle.TunDevice, StringComparison.OrdinalIgnoreCase)).ToArray();

    internal static bool NamedAdapterUp(RuntimeBundle bundle)
    {
        var adapters = NamedAdapters(bundle);
        return adapters.Length == 1 && adapters[0].OperationalStatus == OperationalStatus.Up;
    }

    [System.Runtime.Versioning.SupportedOSPlatform("windows")]
    internal static string CheckAdapter(RuntimeBundle bundle, TunCoreIpv6Configuration effective, out TunAdapterIdentity? proof)
    {
        proof = null;
        var matched = NamedAdapters(bundle);
        if (matched.Length != 1 || matched[0].OperationalStatus != OperationalStatus.Up)
            return "TUN adapter";
        var adapter = matched[0];
        var properties = adapter.GetIPProperties();
        var v4Index = adapter.Supports(NetworkInterfaceComponent.IPv4) ? properties.GetIPv4Properties()?.Index : null;
        var v6Index = effective == TunCoreIpv6Configuration.Configured && adapter.Supports(NetworkInterfaceComponent.IPv6)
            ? properties.GetIPv6Properties()?.Index : null;
        var addresses = properties.UnicastAddresses
            .Where(address => address.Address.AddressFamily == AddressFamily.InterNetwork || effective == TunCoreIpv6Configuration.Configured)
            .Select(address => new TunUnicast(address.Address, address.PrefixLength, address.DuplicateAddressDetectionState)).ToArray();
        return MatchAdapter(bundle, effective, [new(adapter.Id, adapter.Name, adapter.OperationalStatus, v4Index, v6Index, addresses)], out proof);
    }

    internal static string MatchAdapter(RuntimeBundle bundle, TunCoreIpv6Configuration effective, IReadOnlyList<TunAdapter> adapters) =>
        MatchAdapter(bundle, effective, adapters, out _);

    internal static string MatchAdapter(RuntimeBundle bundle, TunCoreIpv6Configuration effective, IReadOnlyList<TunAdapter> adapters,
        out TunAdapterIdentity? proof)
    {
        proof = null;
        if (bundle.TunAddresses is not { } expected || effective is not (TunCoreIpv6Configuration.NotRequested or TunCoreIpv6Configuration.Suppressed or TunCoreIpv6Configuration.Configured))
            return "TUN configuration";
        var matches = adapters.Where(adapter => adapter.Name.Equals(bundle.TunDevice, StringComparison.OrdinalIgnoreCase)).ToArray();
        if (matches.Length != 1 || matches[0].Status != OperationalStatus.Up) return "TUN adapter";
        var selected = matches[0];
        if (string.IsNullOrWhiteSpace(selected.Id)) return "TUN adapter";
        bool Has(IPAddress address, int prefix) => selected.Addresses.Count(item => item.Address.Equals(address)) == 1 &&
            selected.Addresses.Any(item => item.Address.Equals(address) && item.PrefixLength == prefix &&
                item.DadState == DuplicateAddressDetectionState.Preferred);
        if (selected.Ipv4Index is not > 0 || !Has(Ipv4(expected), 30)) return "TUN IPv4 address";
        var v6 = Ipv6(expected);
        if (effective == TunCoreIpv6Configuration.Configured)
        {
            if (v6 is null || selected.Ipv6Index is not > 0 || !Has(v6, 126)) return "TUN IPv6 address";
        }
        else if ((effective == TunCoreIpv6Configuration.NotRequested) != (v6 is null)) return "TUN configuration";
        proof = new(selected.Id, selected.Ipv4Index.Value,
            effective == TunCoreIpv6Configuration.Configured ? selected.Ipv6Index : null);
        return "";
    }

    internal static bool SameIdentity(TunAdapterIdentity? before, TunAdapterIdentity? after) =>
        before is not null && before == after;

    internal static TunIpv6Readiness ConfirmedStartupState(TunCoreIpv6Configuration effective) => effective switch
    {
        TunCoreIpv6Configuration.NotRequested => TunIpv6Readiness.NotRequested,
        TunCoreIpv6Configuration.Suppressed => TunIpv6Readiness.NotConfigured,
        TunCoreIpv6Configuration.Configured => TunIpv6Readiness.AddressReady,
        _ => TunIpv6Readiness.Unknown,
    };

    private const string CapabilityPrefix = "tun-ipv6-";
    internal static string Capability(TunIpv6Readiness state) => CapabilityPrefix + (state switch
    {
        TunIpv6Readiness.NotRequested => "disabled-v1",
        TunIpv6Readiness.NotConfigured => "unavailable-v1",
        TunIpv6Readiness.AddressReady => "address-ready-v1",
        _ => "unknown-v1",
    });
    internal static TunIpv6Readiness? ParseCapability(string[]? capabilities, bool requested)
    {
        var found = capabilities?.Where(value => value is not null && value.StartsWith(CapabilityPrefix, StringComparison.Ordinal)).ToArray() ?? [];
        if (found.Length == 0) return TunIpv6Readiness.Unknown; // legacy service, no evidence
        if (found.Length != 1) return null;
        if (found[0] == Capability(TunIpv6Readiness.Unknown)) return TunIpv6Readiness.Unknown;
        if (!requested && found[0] == Capability(TunIpv6Readiness.NotRequested)) return TunIpv6Readiness.NotRequested;
        if (requested && found[0] == Capability(TunIpv6Readiness.NotConfigured)) return TunIpv6Readiness.NotConfigured;
        if (requested && found[0] == Capability(TunIpv6Readiness.AddressReady)) return TunIpv6Readiness.AddressReady;
        return null;
    }

    internal static string StatusLabel(TunIpv6Readiness state) => state switch
    {
        TunIpv6Readiness.NotConfigured => L.T("IPv6 TUN 不可用"),
        TunIpv6Readiness.Unknown => L.T("IPv6 TUN 状态未确认"),
        _ => "",
    };

    internal static string StatusSuffix(TunIpv6Readiness state) => state switch
    {
        TunIpv6Readiness.NotConfigured => " · " + L.T("IPv6 TUN 不可用，检查系统 IPv6 后重连"),
        TunIpv6Readiness.Unknown => " · " + L.T("IPv6 TUN 状态未确认"),
        _ => "",
    };
}
