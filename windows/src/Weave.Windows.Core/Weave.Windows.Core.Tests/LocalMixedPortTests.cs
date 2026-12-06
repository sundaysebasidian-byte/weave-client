using System.Net;
using System.Net.Sockets;

namespace Weave.Windows.Core.Tests;

[Collection("Native data path")]
public sealed class LocalMixedPortTests
{
    [Fact]
    public void UdpOccupiedTcpFreeCandidateIsNotSelected()
    {
        var candidate = LocalMixedPort.Select();
        using var udp = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp) { ExclusiveAddressUse = true };
        udp.Bind(new IPEndPoint(IPAddress.Loopback, candidate));
        using (var tcp = new TcpListener(IPAddress.Loopback, candidate) { ExclusiveAddressUse = true })
            tcp.Start(); // pre-fix TCP-only selection would accept this candidate
        Assert.Throws<IOException>(() => LocalMixedPort.EnsureAvailable(candidate));
        var actual = LocalMixedPort.Select(firstCandidate: candidate);
        Assert.NotEqual(candidate, actual);
        LocalMixedPort.EnsureAvailable(actual);
    }

    [Fact]
    public void SelectedPortSupportsBothProtocolsAndIsReleasedForTheChild()
    {
        var port = LocalMixedPort.Select();
        Assert.InRange(port, 16384, 49151);
        Assert.Equal(port, LocalMixedPort.Select(firstCandidate: port));
        using var tcp = new TcpListener(IPAddress.Loopback, port) { ExclusiveAddressUse = true };
        tcp.Start();
        using var udp = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp) { ExclusiveAddressUse = true };
        udp.Bind(new IPEndPoint(IPAddress.Loopback, port));
        Assert.Equal(port, ((IPEndPoint)tcp.LocalEndpoint).Port);
        Assert.Equal(port, ((IPEndPoint)udp.LocalEndPoint!).Port);
    }
    [Fact]
    public void CandidateSearchLeavesAnEntireExcludedClientPortRangeAndDoesNotRepeat()
    {
        const int excluded = 54308;
        var ports = LocalMixedPort.Candidates(excluded, 24450, 30000).ToArray();
        Assert.Equal(excluded, ports[0]);
        Assert.Equal(33, ports.Length);
        Assert.Equal(ports.Length, ports.Distinct().Count());
        Assert.All(ports.Skip(1), port => Assert.InRange(port, 16384, 49151));
    }

    [Fact]
    public async Task ReservedUdpAfterConfigBuildRejectsStartBeforeSpawningAndAllowsFreshAttempt()
    {
        if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(8));
        var root = Path.Combine(Path.GetTempPath(), "weave-local-mixed-test-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = new MihomoConfigBuilder().Build([], [], null, null,
                new() { RoutingMode = RoutingMode.Direct, EnableTun = false, Ipv6Enabled = false }, root);
            await using var process = new MihomoProcess(executable);
            using (var udp = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp) { ExclusiveAddressUse = true })
            {
                udp.Bind(new IPEndPoint(IPAddress.Loopback, bundle.MixedPort));
                var failure = await Assert.ThrowsAsync<IOException>(() => process.StartAsync(bundle, deadline.Token));
                Assert.Equal(L.T("本地端口被占用"), failure.Message);
                Assert.False(process.IsRunning);
            }
            await process.StartAsync(bundle, deadline.Token);
            Assert.True(process.IsReady);
        }
        finally { await NativeSessionCleanup.DeleteAsync(root); }
    }
}
