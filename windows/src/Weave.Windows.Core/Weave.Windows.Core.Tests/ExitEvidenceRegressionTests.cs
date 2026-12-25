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
