using System.Net;

namespace Weave.Windows.Core.Tests;

public class ExitEvidenceRegressionTests
{
    [Theory]
    [InlineData(200, false)]
    [InlineData(201, false)]
    [InlineData(204, true)]
    [InlineData(302, false)]
    public async Task ExpectedNoContentIsNotSatisfiedByALoginPage(int code, bool verified)
    {
        using var client = new HttpClient(new ProbeFixture(code));
        var rows = await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None);
        var google = rows.Single(r => r.Name == "Google");
        Assert.Equal(code, google.HttpStatus);
        Assert.Equal(verified, google.EndpointVerified);
        Assert.Contains($"Google: {(verified ? "VERIFIED" : "UNCONFIRMED")}; http={code}", DiagnosticSafeSummary.Build(rows, false));
        Assert.True(rows.Single(r => r.Name == "YouTube").EndpointVerified);
    }

    [Fact]
    public async Task WebsiteEvidenceAndSharedExitFailuresRemainDistinct()
    {
        using var client = new HttpClient(new ProbeFixture(204));
        var results = await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None);
        Assert.Equal(L.T("网站检测已有成功结果，但没有查到出口 IP。两个 IP 查询共用本地代理，不等于系统 IPv4 和 IPv6 都断了。"), NetworkDiagnostics.CompletionText(results));
        Assert.Contains("independent_system_ipv4_ipv6_test=False", DiagnosticSafeSummary.Build(results, false));
    }

    [Fact]
    public void NoSuccessfulWebsitesDoNotImplyIndependentSystemFailures()
    {
        ProbeResult[] rows = [new("代理出口 IPv4", "", Failure: ProbeFailure.Timeout),
            new("代理出口 IPv6", "", Failure: ProbeFailure.Timeout), new("Google", "", 10, 200)];
        Assert.Equal(L.T("两个出口 IP 都未确认，且没有网站通过检测。请先检查当前代理连接；这不是对系统 IPv4 和 IPv6 的独立测试。"), NetworkDiagnostics.CompletionText(rows));
        Assert.Contains("204", rows[2].Details);
    }

    [Fact]
    public void AWorkingIpv4ExitOrAnUnmeasuredIpv6IsNotADoubleFailure()
    {
        var expected = L.T("本次检测已完成；可达不代表解锁或无泄漏");
        Assert.Equal(expected, NetworkDiagnostics.CompletionText([new("代理出口 IPv4", "8.8.8.8"),
            new("代理出口 IPv6", "", Failure: ProbeFailure.Timeout)]));
        Assert.Equal(expected, NetworkDiagnostics.CompletionText([new("代理出口 IPv4", "", Failure: ProbeFailure.Timeout),
            new("代理出口 IPv6", "", Pending: true)]));
    }

    [Theory]
    [InlineData(false, false)]
    [InlineData(false, true)]
    [InlineData(true, false)]
    [InlineData(true, true)]
    public async Task CompleteSplitExitProbeExplainsWebsiteOutcomeWithoutClaimingSystemFamily(bool ipv6, bool websitesPass)
    {
        using var client = new HttpClient(new SplitExitFixture(ipv6, websitesPass));
        var rows = await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None);
        Assert.Equal(11, rows.Count);
        Assert.Equal(ipv6, rows[1].ExitVerified);
        Assert.Equal(!ipv6, rows[0].ExitVerified);
        Assert.Equal(ProbeFailure.Timeout, rows[ipv6 ? 0 : 1].Failure);
        var confirmed = ipv6 ? "IPv6" : "IPv4";
        var unconfirmed = ipv6 ? "IPv4" : "IPv6";
        var expected = websitesPass
            ? L.F($"代理出口 {confirmed} 已确认，{unconfirmed} 未确认，且有网站通过检测。两项共用本地代理，不代表系统双栈状态。")
            : L.F($"代理出口 {confirmed} 已确认，{unconfirmed} 未确认，但无网站通过检测。两项共用本地代理，不代表系统双栈状态；若网页打不开，可检查系统代理。");
        Assert.Equal(expected, NetworkDiagnostics.CompletionText(rows));
        Assert.Contains("independent_system_ipv4_ipv6_test=False", DiagnosticSafeSummary.Build(rows, false));
    }

    [Theory]
    [InlineData("missing")]
    [InlineData("duplicate")]
    [InlineData("pending")]
    [InlineData("both-confirmed")]
    [InlineData("contradictory")]
    public async Task SplitExitHeadlineRequiresCompleteConsistentEvidence(string scenario)
    {
        using var client = new HttpClient(new SplitExitFixture(false, false));
        var rows = (await NetworkDiagnostics.RunUsingClientAsync(client, CancellationToken.None)).ToList();
        switch (scenario)
        {
            case "missing": rows.RemoveAt(rows.Count - 1); break;
            case "duplicate": rows[^1] = rows[^2]; break;
            case "pending": rows[^1] = rows[^1] with { Pending = true }; break;
            case "both-confirmed": rows[1] = new(rows[1].Name, "2606:4700:4700::1111"); break;
            case "contradictory": rows[0] = rows[0] with { Failure = ProbeFailure.Timeout }; break;
        }
        Assert.Equal(L.T("本次检测已完成；可达不代表解锁或无泄漏"), NetworkDiagnostics.CompletionText(rows));
    }

    private sealed class SplitExitFixture(bool ipv6, bool websitesPass) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            var host = request.RequestUri!.Host;
            if (host.EndsWith("ipify.org", StringComparison.Ordinal))
            {
                var isIpv6 = host.StartsWith("api6.", StringComparison.Ordinal);
                if (isIpv6 != ipv6) throw new TaskCanceledException("synthetic family probe timeout");
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) {
                    Content = new StringContent(isIpv6 ? "{\"ip\":\"2606:4700:4700::1111\"}" : "{\"ip\":\"8.8.8.8\"}") });
            }
            // Google 200 is NOT a successful check (it expects HTTP 204).
            return Task.FromResult(new HttpResponseMessage(host == "www.google.com" ? HttpStatusCode.OK :
                websitesPass && host == "www.youtube.com" ? HttpStatusCode.OK : HttpStatusCode.Forbidden));
        }
    }

    private sealed class ProbeFixture(int code) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            var host = request.RequestUri!.Host;
            if (host.EndsWith("ipify.org", StringComparison.Ordinal))
                throw new TaskCanceledException("simulated timeout");
            var response = new HttpResponseMessage(host == "www.google.com" ? (HttpStatusCode)code : HttpStatusCode.OK);
            response.Content = new StringContent("local fixture");
            return Task.FromResult(response);
        }
    }
}
