using System.Net;

namespace Weave.Windows.Core.Tests;

public class DiagnosticTimingTests
{
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task EveryAttemptGetsElapsedTimeWithoutImplyingReachability(bool timeout)
    {
        // A local handler never opens a socket. The timeout case deliberately waits
        // for HttpClient's real per-request deadline, not cancellation of the whole run.
        using var client = new HttpClient(new TimingFixture(timeout)) { Timeout = TimeSpan.FromMilliseconds(timeout ? 200 : 5000) };
        var rows = await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None);
        Assert.Equal(11, rows.Count);
        Assert.All(rows, row =>
        {
            Assert.NotNull(row.Milliseconds);
            Assert.True(row.Milliseconds >= (timeout ? 75 : 10));
            Assert.Contains($"{row.Milliseconds} ms", row.Details);
            if (timeout) { Assert.Equal(ProbeFailure.Timeout, row.Failure); Assert.False(row.ExitVerified || row.EndpointVerified); }
        });
        if (!timeout)
        {
            Assert.True(rows[0].ExitVerified);
            Assert.Equal(ProbeFailure.InvalidResponse, rows[1].Failure);
            Assert.False(rows[1].ExitVerified);
            Assert.All(rows.Skip(2), row => Assert.Equal(ProbeFailure.Connection, row.Failure));
        }
        var summary = DiagnosticSafeSummary.Build(rows, false, DiagnosticRunState.Completed);
        var lines = summary.Split('\n');
        foreach (var (prefix,row) in new[] { ("ipv4_measured=",rows[0]), ("ipv6_measured=",rows[1]) })
            Assert.Contains($"; ms={row.Milliseconds}", Assert.Single(lines, line => line.StartsWith(prefix, StringComparison.Ordinal)));
        Assert.DoesNotContain("8.8.8.8", summary);
        Assert.DoesNotContain("private-fixture", summary);
    }

    [Fact]
    public void AnUnmeasuredExitHasNoInventedZeroDuration()
    {
        var summary = DiagnosticSafeSummary.Build(Array.Empty<ProbeResult>(), false, DiagnosticRunState.NotRun);
        Assert.Contains("ipv4_measured=False; present=False; failure=none; ms=unknown", summary);
        Assert.Contains("ipv6_measured=False; present=False; failure=none; ms=unknown", summary);
    }

    private sealed class TimingFixture(bool timeout) : HttpMessageHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            await Task.Delay(timeout ? Timeout.Infinite : 40, token);
            return request.RequestUri!.Host switch
            {
                "api4.ipify.org" => new(HttpStatusCode.OK) { Content = new StringContent("{\"ip\":\"8.8.8.8\"}") },
                "api6.ipify.org" => new(HttpStatusCode.ServiceUnavailable),
                _ => throw new HttpRequestException(HttpRequestError.ConnectionError, "private-fixture"),
            };
        }
    }
}
