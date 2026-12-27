namespace Weave.Windows.Core.Tests;

public class CoreExitRecoveryOwnerTests
{
    [Fact]
    public void UnexpectedRecoveryRunsWithoutAnExplicitOwner()
    {
        var owner = new CoreExitRecoveryOwner();
        var calls = 0;
        Assert.True(owner.TryUnexpected(() => { calls++; return true; }));
        Assert.False(owner.TryUnexpected(() => { calls++; return false; }));
        Assert.Equal(2, calls);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void IntentionalExitNeverDoesCompetingRecovery(bool callbackResult)
    {
        var owner = new CoreExitRecoveryOwner();
        var calls = 0;
        using (owner.BeginExplicit())
            Assert.False(owner.TryUnexpected(() => { calls++; return callbackResult; }));
        Assert.Equal(0, calls);
        Assert.True(owner.TryUnexpected(() => { calls++; return true; }));
        Assert.Equal(1, calls);
    }

    [Fact]
    public void ExplicitOwnershipIsNotReplaceableWhileActive()
    {
        var owner = new CoreExitRecoveryOwner();
        using var scope = owner.BeginExplicit();
        Assert.Throws<InvalidOperationException>(() => owner.BeginExplicit());
        Assert.False(owner.TryUnexpected(() => throw new InvalidOperationException()));
    }

    [Fact]
    public void OldScopeCannotReleaseNewExplicitOwner()
    {
        var owner = new CoreExitRecoveryOwner();
        var old = owner.BeginExplicit();
        old.Dispose();
        using var next = owner.BeginExplicit();
        old.Dispose();
        Assert.False(owner.TryUnexpected(() => throw new InvalidOperationException()));
        next.Dispose();
        Assert.True(owner.TryUnexpected(() => true));
    }

    [Fact]
    public void UnexpectedRecoveryExceptionDoesNotLeakOwnership()
    {
        var owner = new CoreExitRecoveryOwner();
        var error = new IOException("synthetic recovery failure");
        Assert.Same(error, Assert.Throws<IOException>(() => owner.TryUnexpected(() => throw error)));
        using var scope = owner.BeginExplicit();
        Assert.False(owner.TryUnexpected(() => throw new InvalidOperationException()));
    }

    [Fact]
    public async Task ExplicitClaimWaitsUntilAlreadyEnteredUnexpectedRecoveryReturns()
    {
        var owner = new CoreExitRecoveryOwner();
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        using var claimantStarted = new ManualResetEventSlim();
        var unexpected = Task.Run(() => owner.TryUnexpected(() =>
        {
            entered.Set();
            Assert.True(release.Wait(TimeSpan.FromSeconds(4)));
            return true;
        }));
        try
        {
            Assert.True(entered.Wait(TimeSpan.FromSeconds(4)));
            var claimant = Task.Run(() => { claimantStarted.Set(); return owner.BeginExplicit(); });
            Assert.True(claimantStarted.Wait(TimeSpan.FromSeconds(4)));
            Assert.False(claimant.IsCompleted);
            release.Set();
            Assert.True(await unexpected.WaitAsync(TimeSpan.FromSeconds(4)));
            using var claimed = await claimant.WaitAsync(TimeSpan.FromSeconds(4));
            Assert.False(owner.TryUnexpected(() => throw new InvalidOperationException()));
        }
        finally { release.Set(); }
    }

    [Fact]
    public async Task ClaimDoesNotHoldMonitorAcrossAwaitOrBlockSynchronousStopCallback()
    {
        var owner = new CoreExitRecoveryOwner();
        var calls = 0;
        using (owner.BeginExplicit())
        {
            var callback = Task.Run(() => owner.TryUnexpected(() => { calls++; return true; }));
            Assert.False(await callback.WaitAsync(TimeSpan.FromSeconds(4)));
            Assert.Equal(0, calls);
        }
        Assert.True(owner.TryUnexpected(() => { calls++; return true; }));
        Assert.Equal(1, calls);
    }
}
