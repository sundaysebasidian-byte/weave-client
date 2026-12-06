using System.Net;
using System.Net.NetworkInformation;

namespace Weave.Windows.Core;

internal sealed record TunAddressSpace(string FakeIpv4Range, string Ipv6Address)
{
    private static ReadOnlySpan<byte> Ipv6Prefix => [0xfd, 0x57, 0x65, 0x61, 0x76, 0x65, 0];

    internal static TunAddressSpace Current(bool ipv6Enabled) => Select(NetworkInterface.GetAllNetworkInterfaces()
        .SelectMany(adapter => adapter.GetIPProperties().UnicastAddresses.Select(item => item.Address)), ipv6Enabled);

    internal static TunAddressSpace Select(IEnumerable<IPAddress> assigned, bool ipv6Enabled = true)
    {
        // Mihomo v1.19.30 derives IPv4 /30 from fake-ip-range. Reserve the whole
        // candidate /18; for IPv6 only reserve the corresponding /126 when used.
        var occupied = 0;
        Span<byte> bytes = stackalloc byte[16];
        foreach (var address in assigned)
        {
            if (!address.TryWriteBytes(bytes, out var count)) continue;
            if (count == 4 && bytes[0] == 198 && bytes[1] == 19)
                occupied |= 1 << (bytes[2] / 64);
            else if (ipv6Enabled && count == 16 && bytes[..7].SequenceEqual(Ipv6Prefix) &&
                bytes[7] < 4 && bytes[8..15].IndexOfAnyExcept((byte)0) == -1 && bytes[15] < 4)
                occupied |= 1 << bytes[7];
            if (occupied == 15) break;
        }
        for (var index = 0; index < 4; index++)
            if ((occupied & (1 << index)) == 0)
                return new($"198.19.{index * 64}.1/18", ipv6Enabled ? $"fd57:6561:7665:{index:x}::1/126" : "");
        throw new IOException(L.T("Weave 的候选 TUN 地址段均已被占用。请关闭其他 VPN 的 TUN 后重试。"));
    }
}
