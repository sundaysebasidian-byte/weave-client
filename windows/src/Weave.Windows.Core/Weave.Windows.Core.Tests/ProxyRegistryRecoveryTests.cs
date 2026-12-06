namespace Weave.Windows.Core.Tests;

public class ProxyRegistryRecoveryTests
{
    [Theory]
    [InlineData(null)]
    [InlineData(0)]
    [InlineData(1)]
    public void RestoresOriginalEnabledValueIncludingAbsent(int? prior)
    {
        var b = new ProxyRegistryBackup(prior, null, null, "127.0.0.1:8800");
        int? enabled = 1; string? bypass = "owned-bypass", server = b.OwnedServer;
        ProxyRegistryRecovery.Apply(b, enabled, server, bypass, "owned-bypass", x => enabled = x, x => bypass = x, x => server = x);
        Assert.Equal(prior, enabled); Assert.Null(bypass); Assert.Null(server);
    }

    [Fact]
    public void InterruptedRestoreCanResumeWithoutOverwritingUserEdits()
    {
        var b = new ProxyRegistryBackup(0, "original", "original-bypass", "owned");
        int? enabled = 1; string? bypass = "owned-bypass", server = "owned";
        Assert.Throws<IOException>(() => ProxyRegistryRecovery.Apply(b, enabled, server, bypass, "owned-bypass",
            x => enabled = x, _ => throw new IOException("interrupted"), x => server = x));
        Assert.Equal("owned", server); Assert.Equal(0, enabled);
        bypass = "later-user-edit";
        ProxyRegistryRecovery.Apply(b, enabled, server, bypass, "owned-bypass", x => enabled = x, x => bypass = x, x => server = x);
        Assert.Equal("original", server); Assert.Equal("later-user-edit", bypass);
        ProxyRegistryRecovery.Apply(b, 1, "other-client", "owned-bypass", "owned-bypass",
            _ => Assert.Fail("other client"), _ => Assert.Fail("other client"), _ => Assert.Fail("other client"));
    }
}
