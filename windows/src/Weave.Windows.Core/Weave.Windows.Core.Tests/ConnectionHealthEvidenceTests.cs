using System.Collections.Concurrent;
using System.Net;

namespace Weave.Windows.Core.Tests;

public class ConnectionHealthEvidenceTests
{
    [Theory]
    [InlineData(true, 502, 204, ConnectionHealthState.ProxyUnconfirmed, 0)]
    [InlineData(false, 502, 204, ConnectionHealthState.ProxyUnconfirmed, 0)]
    [InlineData(false, 204, 502, ConnectionHealthState.Reachable, 0)]
    [InlineData(true, 204, 200, ConnectionHealthState.TunUnconfirmed, 1)]
    [InlineData(true, 204, 302, ConnectionHealthState.TunUnconfirmed, 1)]
    [InlineData(true, 204, 502, ConnectionHealthState.TunUnconfirmed, 1)]
    [InlineData(true, 204, 204, ConnectionHealthState.Reachable, 1)]
    public async Task DistinguishesExplicitProxyAndWindowsRouteWithoutDirectFallback(
        bool requiresTun, int proxyCode, int windowsCode, ConnectionHealthState expected, int expectedWindowsClients)
    {
        var proxy = new Stub(proxyCode);
        var windows = new Stub(windowsCode);
        int windowsClients = 0;
        using var client = new HttpClient(proxy);
        var state = await ConnectionHealth.CheckPathsAsync(client, requiresTun,
            () => { windowsClients++; return new HttpClient(windows); }, CancellationToken.None);
        Assert.Equal(expected, state);
        Assert.Equal(expectedWindowsClients, windowsClients);
        Assert.Equal(2, proxy.Requests.Count);
        if (expectedWindowsClients == 0) Assert.Empty(windows.Requests);
        else Assert.Equal(proxy.Requests.Order(StringComparer.Ordinal), windows.Requests.Order(StringComparer.Ordinal));
        if (state == ConnectionHealthState.TunUnconfirmed)
        {
            var message = ConnectionHealth.Description(state);
            Assert.StartsWith("W-N02", message);
            Assert.Contains(L.T("隐私"), message);
            Assert.Contains(L.T("检查系统代理"), message);
            Assert.DoesNotContain("关闭其他客户端", message);
            Assert.DoesNotContain("Turn off other", message);
        }
    }

    private sealed class Stub(int status) : HttpMessageHandler
    {
        internal ConcurrentQueue<string> Requests { get; } = new();
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            Requests.Enqueue(request.RequestUri!.AbsoluteUri);
            return Task.FromResult(new HttpResponseMessage((HttpStatusCode)status));
        }
    }
}
