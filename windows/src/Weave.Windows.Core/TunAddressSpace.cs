using System.Net;
using System.Net.NetworkInformation;

namespace Weave.Windows.Core;

internal sealed record TunAddressSpace(string FakeIpv4Range, string Ipv6Address)
{
    private static ReadOnlySpan<byte> Ipv6Prefix => [0xfd, 0x57, 0x65, 0x61, 0x76, 0x65, 0];

    internal static TunAddressSpace Current(bool ipv6Enabled) => SelectPrefixes(NetworkInterface.GetAllNetworkInterfaces()
        .SelectMany(adapter => adapter.GetIPProperties().UnicastAddresses.Select(item => (item.Address, item.PrefixLength))), ipv6Enabled);

    // Point-only callers describe host prefixes. Preserve these semantics.
    internal static TunAddressSpace Select(IEnumerable<IPAddress> assigned, bool ipv6Enabled = true) =>
        SelectPrefixes(assigned.Select(address => (address, address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork ? 32 : 128)), ipv6Enabled);

    internal static TunAddressSpace SelectPrefixes(IEnumerable<(IPAddress Address, int PrefixLength)> assigned, bool ipv6Enabled = true)
    {
        // Reserve the whole candidate /18 or /126 against each attached subnet,
        // including when the other adapter's host address is outside our pool.
        // Two CIDR networks intersect iff their first min(prefixes) bits match.
        var occupied = 0;
        Span<byte> bytes = stackalloc byte[16];
        Span<byte> candidate = stackalloc byte[16];
        foreach (var (address, prefixLength) in assigned)
        {
            if (!address.TryWriteBytes(bytes, out var count) || (count != 4 && (count != 16 || !ipv6Enabled))) continue;
            if (prefixLength < 0 || prefixLength > count * 8)
                throw new ArgumentOutOfRangeException(nameof(assigned), "Invalid interface prefix length.");
            candidate.Clear();
            if (count == 4)
            {
                candidate[0] = 198;
                candidate[1] = 19;
                for (var index = 0; index < 4; index++)
                {
                    candidate[2] = (byte)(index * 64);
                    if (SharesPrefix(bytes[..4], candidate[..4], Math.Min(prefixLength, 18)))
                        occupied |= 1 << index;
                }
            }
            else
            {
                Ipv6Prefix.CopyTo(candidate);
                for (var index = 0; index < 4; index++)
                {
                    candidate[7] = (byte)index;
                    if (SharesPrefix(bytes, candidate, Math.Min(prefixLength, 126)))
                        occupied |= 1 << index;
                }
            }
            if (occupied == 15) break;
        }
        for (var index = 0; index < 4; index++)
            if ((occupied & (1 << index)) == 0)
                return new($"198.19.{index * 64}.1/18", ipv6Enabled ? $"fd57:6561:7665:{index:x}::1/126" : "");
        throw new IOException(L.T("Weave 的候选 TUN 地址段均已被占用。请关闭其他 VPN 的 TUN 后重试。"));
    }

    private static bool SharesPrefix(ReadOnlySpan<byte> first, ReadOnlySpan<byte> second, int length)
    {
        var wholeBytes = length / 8;
        if (!first[..wholeBytes].SequenceEqual(second[..wholeBytes])) return false;
        var remaining = length % 8;
        if (remaining == 0) return true;
        var mask = 0xff << (8 - remaining);
        return (first[wholeBytes] & mask) == (second[wholeBytes] & mask);
    }
}
