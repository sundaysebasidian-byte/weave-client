using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Weave.Windows.Core.Tests;

public class ProxyTunnelDiagnosticTests
{
    [Theory]
    [InlineData("missing")]
    [InlineData("duplicate")]
    [InlineData("pending")]
    [InlineData("website-success")]
    [InlineData("timeout")]
    public void PartialOrConflictingEvidenceDoesNotAttributeTheWholeRunToAProxy(string scenario)
    {
        var rows = NetworkDiagnostics.Targets.Select(target => new ProbeResult(target.Name, "", Failure: ProbeFailure.ProxyAuthentication))
            .Prepend(new("代理出口 IPv6", "", Failure: ProbeFailure.ProxyAuthentication))
            .Prepend(new("代理出口 IPv4", "", Failure: ProbeFailure.ProxyAuthentication)).ToList();
        switch (scenario)
        {
            case "missing": rows.RemoveAt(rows.Count - 1); break;
            case "duplicate": rows[^1] = rows[^2]; break;
            case "pending": rows[^1] = rows[^1] with { Pending = true }; break;
            case "website-success": rows[^1] = new(rows[^1].Name, "", 10, 200); break;
            case "timeout": rows[^1] = new(rows[^1].Name, "", Failure: ProbeFailure.Timeout); break;
        }
        Assert.NotEqual(L.T("代理需要身份验证，未建立 HTTPS 隧道。请检查当前代理配置；网站和出口状态仍未确认。"),
            NetworkDiagnostics.CompletionText(rows));
        Assert.NotEqual(L.T("代理未建立 HTTPS 隧道。请检查当前代理连接；本次没有验证网站或出口状态。"),
            NetworkDiagnostics.CompletionText(rows));
    }

    [Theory]
    [InlineData(407, "ProxyAuthentication", "代理需要身份验证，未建立 HTTPS 隧道。请检查当前代理配置；网站和出口状态仍未确认。")]
    [InlineData(502, "ProxyTunnel", "代理未建立 HTTPS 隧道。请检查当前代理连接；本次没有验证网站或出口状态。")]
    public async Task RealMixedPortRejectionIsNeitherAnOriginResponseNorTwoBrokenStacks(
        int status, string expectedFailure, string expectedSummary)
    {
        // Use the same proxy-configured entry point as the dashboard. The peer responds
        // locally to CONNECT and has no upstream or name resolver.
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var server = AcceptLocalRequests();
        IReadOnlyList<ProbeResult> rows;
        try
        {
            var port = ((IPEndPoint)listener.LocalEndpoint).Port;
            rows = await NetworkDiagnostics.RunAsync(new(port, false, new Dictionary<string,int>()), deadline.Token);
        }
        finally
        {
            await deadline.CancelAsync();
            await server;
        }
        Assert.Equal(11, seen.Count);
        Assert.Equal(11, rows.Count);
        Assert.All(rows, row =>
        {
            Assert.Equal(expectedFailure, row.Failure?.ToString());
            Assert.Null(row.HttpStatus); // A proxy response isn't the destination's HTTP status.
            Assert.False(row.EndpointVerified);
            Assert.False(row.ExitVerified);
        });
        Assert.Equal(L.T(expectedSummary), NetworkDiagnostics.CompletionText(rows));
        Assert.DoesNotContain("private-fixture-detail", DiagnosticSafeSummary.Build(rows, false));
        Assert.Contains($"failure={expectedFailure}", DiagnosticSafeSummary.Build(rows, false));

        async Task AcceptLocalRequests()
        {
            try
            {
                while (true)
                {
                    using var socket = await listener.AcceptTcpClientAsync(deadline.Token);
                    using var stream = socket.GetStream();
                    using var reader = new StreamReader(stream, Encoding.ASCII, false, 1024, leaveOpen: true);
                    var request = await reader.ReadLineAsync(deadline.Token);
                    Assert.NotNull(request);
                    var parts = request.Split(' ');
                    Assert.Equal("CONNECT", parts[0]); // no TLS or origin connection has been established
                    Assert.EndsWith(":443", parts[1]);
                    seen.Add(parts[1]);
                    while (!string.IsNullOrEmpty(await reader.ReadLineAsync(deadline.Token))) { }
                    var message = $"HTTP/1.1 {status} private-fixture-detail\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    await stream.WriteAsync(Encoding.ASCII.GetBytes(message), deadline.Token);
                }
            }
            catch (OperationCanceledException) when (deadline.IsCancellationRequested) { }
        }
    }
}