using System.Net;

namespace Weave.Windows.Core.Tests;

public sealed class TunAddressSpaceTests
{
    [Fact]
    public void AvoidsTheDefaultMihomoAdapterAddresses()
    {
        var selected = TunAddressSpace.Select([IPAddress.Parse("198.18.0.1"), IPAddress.Parse("fdfe:dcba:9876::1")]);
        Assert.Equal("198.19.0.1/18", selected.FakeIpv4Range);
        Assert.Equal("fd57:6561:7665:0::1/126", selected.Ipv6Address);
    }

    [Theory]
    [InlineData("198.19.0.1")]
    [InlineData("198.19.63.254")]
    [InlineData("fd57:6561:7665::2")]
    public void SkipsAnOccupiedIpv4PoolOrIpv6Subnet(string occupied)
    {
        var selected = TunAddressSpace.Select([IPAddress.Parse(occupied)]);
        Assert.Equal("198.19.64.1/18", selected.FakeIpv4Range);
        Assert.Equal("fd57:6561:7665:1::1/126", selected.Ipv6Address);
    }

    [Fact]
    public void DoesNotReuseAnOccupiedAddressWhenAllCandidatesAreTaken()
    {
        var occupied = Enumerable.Range(0, 4).Select(index => IPAddress.Parse($"198.19.{index * 64}.1"));
        Assert.Throws<IOException>(() => TunAddressSpace.Select(occupied));
    }
    [Fact]
    public void IPv4OnlyIgnoresOccupiedIPv6SlotsButStillAvoidsBusyIPv4Pools()
    {
        var assigned = Enumerable.Range(0, 4).Select(index => IPAddress.Parse($"fd57:6561:7665:{index:x}::2"))
            .Append(IPAddress.Parse("198.19.0.14")).ToArray();
        Assert.Throws<IOException>(() => TunAddressSpace.Select(assigned));
        Assert.Equal(new TunAddressSpace("198.19.64.1/18", ""), TunAddressSpace.Select(assigned, ipv6Enabled: false));
    }

    [Fact]
    public void ConsumesJustOnePassAndStopsAfterAllSlotsAreOccupied()
    {
        IEnumerable<IPAddress> Addresses()
        {
            for (var index = 0; index < 4; index++) yield return IPAddress.Parse($"198.19.{index * 64}.2");
            throw new InvalidOperationException("No addresses after this point affect the result");
        }
        Assert.Throws<IOException>(() => TunAddressSpace.Select(Addresses()));
    }

    // Actual interface observations consist of an assigned host address and
    // the attached subnet prefix, not only the one assigned host bit pattern.
    private static TunAddressSpace SelectAssigned(IEnumerable<(IPAddress Address, int PrefixLength)> assigned,
        bool ipv6Enabled = true) => TunAddressSpace.SelectPrefixes(assigned, ipv6Enabled);

    [Theory]
    [InlineData("198.18.0.1", 15)]
    [InlineData("fd57:6561:7665:3:abcd::1", 62)]
    public void RefusesWhenOneAttachedPrefixCoversAllCandidatePools(string host, int prefix)
    {
        Assert.Throws<IOException>(() => SelectAssigned([(IPAddress.Parse(host), prefix)]));
    }

    [Theory]
    [InlineData("198.19.96.1", 17, 2)]
    [InlineData("fd57:6561:7665:0:abcd::1", 64, 1)]
    [InlineData("fd57:6561:7665:1::1000", 63, 2)]
    [InlineData("198.19.1.2", 18, 1)]
    [InlineData("fd57:6561:7665::2", 127, 1)]
    [InlineData("198.18.255.254", 16, 0)]
    [InlineData("fd57:6561:7665:4:abcd::1", 62, 0)]
    [InlineData("198.19.64.2", 26, 0)]
    public void SelectsFirstWholeNonoverlappingPool(string host, int prefix, int index)
    {
        var result = SelectAssigned([(IPAddress.Parse(host), prefix)]);
        Assert.Equal(new TunAddressSpace($"198.19.{index * 64}.1/18", $"fd57:6561:7665:{index:x}::1/126"), result);
    }

    [Fact]
    public void MixedFamilyAttachedPrefixesCanExhaustEveryPairedCandidate()
    {
        Assert.Throws<IOException>(() => SelectAssigned([
            (IPAddress.Parse("198.19.10.10"), 17), (IPAddress.Parse("fd57:6561:7665:3:abcd::1"), 63)]));
    }

    [Fact]
    public void IPv4OnlyIgnoresOverlappingIPv6Prefixes()
    {
        var result = SelectAssigned([(IPAddress.Parse("fd57:6561:7665:3:abcd::1"), 62)], ipv6Enabled: false);
        Assert.Equal(new TunAddressSpace("198.19.0.1/18", ""), result);
    }

    [Fact]
    public void SingleBroadPrefixExhaustsInOnePassWithoutReadingLaterEntries()
    {
        IEnumerable<(IPAddress, int)> Attached()
        {
            yield return (IPAddress.Parse("198.18.0.1"), 15);
            throw new InvalidOperationException("Nothing after all pools are occupied can change the result");
        }
        Assert.Throws<IOException>(() => SelectAssigned(Attached()));
    }

    [Theory]
    [InlineData("198.19.0.2", -1)]
    [InlineData("198.19.0.2", 33)]
    [InlineData("fd57:6561:7665::2", 129)]
    public void InvalidAttachedPrefixCannotBeTreatedAsFree(string host, int prefix)
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => SelectAssigned([(IPAddress.Parse(host), prefix)]));
    }

    [Theory]
    [InlineData("192.0.2.4", 0)]
    [InlineData("2001:db8::4", 0)]
    public void ZeroPrefixRepresentsEveryAddressOfItsLiteralFamily(string host, int prefix)
    {
        Assert.Throws<IOException>(() => SelectAssigned([(IPAddress.Parse(host), prefix)]));
    }

    [Theory]
    [InlineData("198.19.0.0", 32, 1)]
    [InlineData("198.19.63.255", 32, 1)]
    [InlineData("fd57:6561:7665::", 128, 1)]
    [InlineData("fd57:6561:7665::3", 128, 1)]
    [InlineData("fd57:6561:7665::4", 128, 0)]
    public void FullLengthHostPrefixesPreserveExistingPointSemantics(string host, int prefix, int index)
    {
        var address = IPAddress.Parse(host);
        var expected = new TunAddressSpace($"198.19.{index * 64}.1/18", $"fd57:6561:7665:{index:x}::1/126");
        Assert.Equal(expected, TunAddressSpace.Select([address]));
        Assert.Equal(expected, SelectAssigned([(address, prefix)]));
    }

    [Fact]
    public void MappedIpv6KeepsItsLiteralFamilyAndZoneDoesNotEraseAddressOverlap()
    {
        var mapped = IPAddress.Parse("::ffff:198.19.0.1");
        Assert.True(mapped.IsIPv4MappedToIPv6);
        var first = new TunAddressSpace("198.19.0.1/18", "fd57:6561:7665:0::1/126");
        var second = new TunAddressSpace("198.19.64.1/18", "fd57:6561:7665:1::1/126");
        // Mapped literals do not become assigned IPv4 subnets.
        Assert.Equal(first, TunAddressSpace.Select([mapped]));
        Assert.Equal(first, SelectAssigned([(mapped, 120), (mapped, 128)]));
        // Scope is not part of CIDR address bits. An attached ULA still
        // conflicts with a candidate in that network. Unrelated link-local does not.
        var scoped = new IPAddress(IPAddress.Parse("fd57:6561:7665::2").GetAddressBytes(), 7);
        Assert.Equal(second, TunAddressSpace.Select([scoped]));
        Assert.Equal(second, SelectAssigned([(scoped, 128)]));
        var outside = new IPAddress(IPAddress.Parse("fd57:6561:7665:0:abcd::1").GetAddressBytes(), 9);
        Assert.Equal(second, SelectAssigned([(outside, 64)]));
        var linkLocal = new IPAddress(IPAddress.Parse("fe80::1").GetAddressBytes(), 7);
        Assert.Equal(first, SelectAssigned([(linkLocal, 64)]));
    }

    [Fact]
    public void IPv4OnlyIgnoresIpv6ZeroAndIrrelevantMalformedPrefixes()
    {
        var result = SelectAssigned([
            (IPAddress.Parse("2001:db8::4"), 0), (IPAddress.Parse("fd57:6561:7665::4"), 129)],
            ipv6Enabled: false);
        Assert.Equal(new TunAddressSpace("198.19.0.1/18", ""), result);
    }

    [Fact]
    public void EveryPrefixLengthMatchesIndependentIntegerIntervalOracle()
    {
        // Independent arithmetic: compare inclusive integer interval endpoints,
        // not the implementation's shared-prefix byte masks. All are synthetic.
        static bool Overlap(IPAddress a, int ap, IPAddress b, int bp)
        {
            var aa = a.GetAddressBytes();
            var bb = b.GetAddressBytes();
            if (aa.Length != bb.Length) return false;
            var av = new System.Numerics.BigInteger(aa, isUnsigned: true, isBigEndian: true);
            var bv = new System.Numerics.BigInteger(bb, isUnsigned: true, isBigEndian: true);
            var asize = System.Numerics.BigInteger.One << (aa.Length * 8 - ap);
            var bsize = System.Numerics.BigInteger.One << (bb.Length * 8 - bp);
            var amin = (av / asize) * asize;
            var bmin = (bv / bsize) * bsize;
            return amin <= bmin + bsize - 1 && bmin <= amin + asize - 1;
        }
        string[] addresses = [
            "198.18.0.1", "198.18.255.254", "198.19.0.1", "198.19.63.254",
            "198.19.96.1", "198.20.0.1",
            "fd57:6561:7665::2", "fd57:6561:7665:0:abcd::1",
            "fd57:6561:7665:1::1000", "fd57:6561:7665:3:abcd::1",
            "fd57:6561:7665:4:abcd::1", "::ffff:198.19.0.1"];
        int checkedRows = 0;
        foreach (var host in addresses)
        {
            var address = IPAddress.Parse(host);
            for (var prefix = 0; prefix <= address.GetAddressBytes().Length * 8; prefix++)
                foreach (bool ipv6Enabled in new[] { false, true })
                {
                    int expectedIndex = -1;
                    for (int slot = 0; slot < 4; slot++)
                    {
                        if (Overlap(address, prefix, IPAddress.Parse($"198.19.{slot * 64}.0"), 18) ||
                            (ipv6Enabled && Overlap(address, prefix, IPAddress.Parse($"fd57:6561:7665:{slot:x}::"), 126)))
                            continue;
                        expectedIndex = slot;
                        break;
                    }
                    if (expectedIndex < 0)
                        Assert.Throws<IOException>(() => SelectAssigned([(address, prefix)], ipv6Enabled));
                    else
                        Assert.Equal(new TunAddressSpace($"198.19.{expectedIndex * 64}.1/18",
                                ipv6Enabled ? $"fd57:6561:7665:{expectedIndex:x}::1/126" : ""),
                            SelectAssigned([(address, prefix)], ipv6Enabled));
                    checkedRows++;
                }
        }
        Assert.Equal(1944, checkedRows);
    }
}
