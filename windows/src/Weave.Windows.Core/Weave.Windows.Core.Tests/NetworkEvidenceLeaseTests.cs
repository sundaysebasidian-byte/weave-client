namespace Weave.Windows.Core.Tests;

public sealed class NetworkEvidenceLeaseTests
{
    [Theory]
    [InlineData(true, true, true)]
    [InlineData(true, true, false)]
    [InlineData(true, false, true)]
    [InlineData(true, false, false)]
    [InlineData(false, true, true)]
    [InlineData(false, true, false)]
    [InlineData(false, false, true)]
    [InlineData(false, false, false)]
    public void MatchRequiresExactEndpointReferenceRevisionAndReadiness(bool sameEndpoint, bool sameRevision, bool connected)
    {
        var endpoint = new ConnectionEndpoint(49152, false, new Dictionary<string, int>());
        var lease = new DiagnosticEvidenceIdentity(endpoint, 19);
        // Even record equality is insufficient for a replacement session.
        var current = sameEndpoint ? endpoint : endpoint with { };
        Assert.Equal(endpoint, current);
        Assert.Equal(sameEndpoint && sameRevision && connected, lease.Matches(current, sameRevision ? 19 : 20, connected));
    }

    [Fact]
    public void AbsentEndpointNeverMatchesEvenWhenRevisionAndReadinessAreClaimed()
    {
        var lease = new DiagnosticEvidenceIdentity(new ConnectionEndpoint(49152, true, new Dictionary<string, int>()), 2);
        Assert.False(lease.Matches(null, 2, true));
    }
}
