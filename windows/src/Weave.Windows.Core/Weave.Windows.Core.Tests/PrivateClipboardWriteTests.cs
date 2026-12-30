using System.Runtime.InteropServices;

namespace Weave.Windows.Core.Tests;

public sealed class PrivateClipboardWriteTests
{
    [Theory]
    [InlineData("https://192.0.2.1:43210/synthetic-invitation", false)]
    [InlineData("https://192.0.2.1:43210/synthetic-invitation", true)]
    [InlineData("节点 東京 01", false)]
    [InlineData("节点 東京 01", true)]
    [InlineData("Synthetic diagnostic summary\nIPv4: unknown", false)]
    [InlineData("Synthetic diagnostic summary\nIPv4: unknown", true)]
    public void ReportsActualResultOfOnePrivateWrite(string text, bool platformAccepted)
    {
        // Synthetic adapter only: no system clipboard, network, or credentials.
        var clipboard = "old clipboard sentinel";
        var calls = 0;
        var result = PrivateClipboardWrite.TryWrite(() =>
        {
            calls++;
            if (platformAccepted) clipboard = text;
            return platformAccepted;
        });
        Assert.Equal(platformAccepted, result);
        Assert.Equal(1, calls);
        Assert.Equal(platformAccepted ? text : "old clipboard sentinel", clipboard);
    }

    [Theory]
    [InlineData("com")]
    [InlineData("invalid-operation")]
    [InlineData("access-denied")]
    public void ExpectedPlatformExceptionsReportFailureWithoutRetry(string kind)
    {
        Exception error = kind switch
        {
            "com" => new COMException("unavailable", unchecked((int)0x800401D0)),
            "invalid-operation" => new InvalidOperationException("not ready"),
            _ => new UnauthorizedAccessException("denied"),
        };
        int calls = 0;
        Assert.False(PrivateClipboardWrite.TryWrite(() => { calls++; throw error; }));
        Assert.Equal(1, calls);
    }

    [Theory]
    [InlineData("io")]
    [InlineData("canceled")]
    [InlineData("argument")]
    public void UnexpectedFailuresAreNotClaimedSuccessfulOrSwallowed(string kind)
    {
        Exception error = kind switch
        {
            "io" => new IOException("unexpected"),
            "canceled" => new OperationCanceledException(),
            _ => new ArgumentException("unexpected"),
        };
        int calls = 0;
        var observed = Record.Exception(() => PrivateClipboardWrite.TryWrite(() => { calls++; throw error; }));
        Assert.Same(error, observed);
        Assert.Equal(1, calls);
    }

    [Fact]
    public void ARejectedWriteCanOnlyBeRetriedByAnotherExplicitAction()
    {
        var calls = 0;
        bool Attempt() => PrivateClipboardWrite.TryWrite(() => ++calls == 2);
        Assert.False(Attempt());
        Assert.Equal(1, calls);
        Assert.True(Attempt());
        Assert.Equal(2, calls);
    }
}
