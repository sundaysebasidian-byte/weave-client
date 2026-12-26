using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class LiveConnectionProtocolTests
{
    [Theory]
    [InlineData("", (int)LiveConnectionProtocol.All, true)]
    [InlineData("", (int)LiveConnectionProtocol.Tcp, false)]
    [InlineData("", (int)LiveConnectionProtocol.Udp, false)]
    [InlineData("", (int)LiveConnectionProtocol.Unknown, true)]
    [InlineData("TCP", (int)LiveConnectionProtocol.All, true)]
    [InlineData("TCP", (int)LiveConnectionProtocol.Tcp, true)]
    [InlineData("TCP", (int)LiveConnectionProtocol.Udp, false)]
    [InlineData("TCP", (int)LiveConnectionProtocol.Unknown, false)]
    [InlineData("UDP", (int)LiveConnectionProtocol.All, true)]
    [InlineData("UDP", (int)LiveConnectionProtocol.Tcp, false)]
    [InlineData("UDP", (int)LiveConnectionProtocol.Udp, true)]
    [InlineData("UDP", (int)LiveConnectionProtocol.Unknown, false)]
    public void ExactCanonicalWireFieldOnly(string network, int protocol, bool expected) =>
        Assert.Equal(expected, new LiveConnection(Guid.NewGuid(), "tcp-host.invalid", network, "TCP-Match", 1, 2).MatchesInspectorProtocol((LiveConnectionProtocol)protocol));

    [Fact]
    public void FuzzyTextAndExactProtocolComposeWithoutChangingExistingQueryOrOrder()
    {
        var misleadingHost = new LiveConnection(Guid.NewGuid(), "tcp-host.invalid", "UDP", "Match", 1, 2);
        var misleadingRule = new LiveConnection(Guid.NewGuid(), "bravo.invalid", "UDP", "TCP-Match", 3, 4);
        var verified = new LiveConnection(Guid.NewGuid(), "udp-host.invalid", "TCP", "Match", 5, 6);
        var unknown = new LiveConnection(Guid.NewGuid(), "unknown.invalid", "", "Match", 0, 0);
        LiveConnection[] rows = [misleadingHost, misleadingRule, verified, unknown];
        Assert.Equal([misleadingHost, misleadingRule, verified], rows.Where(r => r.MatchesInspectorFilter("TCP")));
        Assert.Equal([verified], rows.Where(r => r.MatchesInspectorFilter("TCP") && r.MatchesInspectorProtocol(LiveConnectionProtocol.Tcp)));
        Assert.Equal([misleadingHost, misleadingRule], rows.Where(r => r.MatchesInspectorProtocol(LiveConnectionProtocol.Udp)));
        Assert.Equal([unknown], rows.Where(r => r.MatchesInspectorProtocol(LiveConnectionProtocol.Unknown)));
        Assert.Equal([misleadingHost, misleadingRule, verified, unknown], rows.Where(r => r.MatchesInspectorProtocol(LiveConnectionProtocol.All)));
    }
}