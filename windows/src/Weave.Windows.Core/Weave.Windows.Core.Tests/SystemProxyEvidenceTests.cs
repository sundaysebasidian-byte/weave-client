namespace Weave.Windows.Core.Tests;

public class SystemProxyEvidenceTests
{
    [Theory]
    [InlineData(null, "None")]
    [InlineData("  ", "None")]
    [InlineData("127.0.0.1:49152", "Weave")]
    [InlineData("127.0.0.1:4915", "Other")]
    [InlineData("127.0.0.12:49152", "Other")]
    [InlineData("work.example:8080", "Other")]
    [InlineData("https=127.0.0.1:49152; HTTP=127.0.0.1:49152", "Weave")]
    [InlineData("https=127.0.0.1:49152;http=work.example:8080", "HttpsOnlyWeave")]
    [InlineData(" HTTPS =work.example:8080; http =127.0.0.1:49152 ", "HttpOnlyWeave")]
    [InlineData("http=127.0.0.1:49153;https=elsewhere.example:443", "Other")]
    [InlineData("http=127.0.0.1:49152;https=name:secret@work.example:80", "Unknown")]
    // Only exact address spelling is compared, never DNS alias or socket equivalence.
    [InlineData("http=127.0.0.1:49152;https=127.0.0.1:049152", "HttpOnlyWeave")]
    [InlineData("https=127.0.0.1:49152;http=localhost:49152", "HttpsOnlyWeave")]
    [InlineData("https=127.0.0.1:49152", "Unknown")]
    [InlineData("http=127.0.0.1:49152;https=127.0.0.1:49152;unknown=bad", "Unknown")]
    [InlineData("https=work.example:80;https=127.0.0.1:49152;http=127.0.0.1:49152", "Unknown")]
    [InlineData("https=127.0.0.1:49152;http=https://work.example:80", "Unknown")]
    [InlineData("127.0.0.1:49152;work.example:80", "Unknown")]
    [InlineData("name:secret@work.example:80", "Unknown")]
    [InlineData("127.0.0.1:99999", "Unknown")]
    public void ClassifiesOnlyUnambiguousManualSettings(string? raw, string expected)
    {
        foreach (var automatic in new[]{false,true})
        {
            var result=SystemProxyEvidence.Inspect(49152,raw,automatic);
            Assert.Equal(expected,result.Manual.ToString()); Assert.Equal(automatic,result.Automatic);
            Assert.DoesNotContain("work.example",result.ToString()); Assert.DoesNotContain("secret",result.ToString());
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task BothConnectedModesInspectManualProxyOnce(bool tun)
    {
        var endpoint = new ConnectionEndpoint(49152, tun, new Dictionary<string,int>());
        var calls = new List<int>();
        var result = await SystemProxySnapshot.ReadAsync(endpoint, () => true, port =>
        {
            calls.Add(port); return Task.FromResult<SystemProxyEvidence?>(new(ManualWebProxy.Other, true));
        });
        Assert.Equal([49152], calls);
        Assert.Equal(new SystemProxySnapshot(true, tun, new(ManualWebProxy.Other, true)), result);
    }

    [Fact]
    public async Task InactiveSessionsAreNotReadAndChangedSessionsDiscardReturnedEvidence()
    {
        var endpoint = new ConnectionEndpoint(49152, true, new Dictionary<string,int>());
        foreach (var e in new ConnectionEndpoint?[]{null,endpoint})
            Assert.Equal(new(false, false, null),await SystemProxySnapshot.ReadAsync(e, () => false, _ => throw new Exception("Unexpected access")));
        bool current = true;
        var result = await SystemProxySnapshot.ReadAsync(endpoint, () => current, _ =>
        {
            current = false; return Task.FromResult<SystemProxyEvidence?>(new(ManualWebProxy.Weave, true));
        });
        Assert.Equal(new(false, false, null), result);
    }

    [Fact]
    public async Task UnavailableWindowsObservationDoesNotBecomeAConfirmedProxyRoute()
    {
        var result = await SystemProxySnapshot.ReadAsync(new(49152, true, new Dictionary<string,int>()), () => true,
            _ => Task.FromResult<SystemProxyEvidence?>(null));
        Assert.Equal(new(true, true, null), result);
    }

    [Fact]
    public void ClosingADialogDoesNotTurnTheConnectionOff()
    {
        Assert.Equal("Close",L.Translate("关闭面板","en"));
        Assert.Equal("Off",L.Translate("关闭","en"));
    }

    [Fact]
    public void InvalidPortOrUnboundedInputRemainsUnknown()
    {
        Assert.Equal(ManualWebProxy.Unknown,SystemProxyEvidence.Inspect(0,"127.0.0.1:0",false).Manual);
        Assert.Equal(ManualWebProxy.Unknown,SystemProxyEvidence.Inspect(1,new string('x',8193),false).Manual);
    }
}
