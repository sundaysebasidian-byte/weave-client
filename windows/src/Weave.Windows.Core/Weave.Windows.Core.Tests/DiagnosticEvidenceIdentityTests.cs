namespace Weave.Windows.Core.Tests;

public sealed class DiagnosticEvidenceIdentityTests
{
    private static readonly ConnectionEndpoint Session = new(49152, false, new Dictionary<string, int>());
    private const long Initial = 7;

    [Fact]
    public void CompletedEvidenceFromExactCurrentSessionIsCurrent()
    {
        var identity = new DiagnosticEvidenceIdentity(Session, Initial);
        Assert.False(Historical(identity, Initial, Session, true));
    }

    [Fact]
    public void LateRevisionBeforeQueuedUiStatusUpdateMakesFrozenReportHistorical()
    {
        var revision = Initial;
        var identity = new DiagnosticEvidenceIdentity(Session, revision);
        // The queued UI notification has not yet applied its sticky historical flag.
        Interlocked.Increment(ref revision);
        var historical = DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, identity,
            () => Interlocked.Read(ref revision), () => Session, () => true);
        Assert.True(historical);
        var now = new DateTimeOffset(2026, 12, 25, 23, 0, 0, TimeSpan.Zero);
        var report = DiagnosticSafeSummary.Capture(Array.Empty<ProbeResult>(), historical,
            DiagnosticRunState.Completed, now.AddSeconds(-3), now);
        Assert.Contains("historical=True", report.Text);
        Assert.Contains("historical_scope=at_preview", report.Text);
    }

    [Fact]
    public void RevisionChangingInsideConnectionReadIsHistoricalEvenIfEndpointAndReadyMatch()
    {
        var revision = Initial;
        var identity = new DiagnosticEvidenceIdentity(Session, revision);
        var readCount = 0;
        var historical = DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, identity,
            () => Interlocked.Read(ref revision),
            () => { if (++readCount == 1) Interlocked.Increment(ref revision); return Session; }, () => true);
        Assert.True(historical);
        Assert.Equal(2, readCount);
    }

    [Fact]
    public void EqualValuedReplacementAndDisconnectedSessionAreHistorical()
    {
        var identity = new DiagnosticEvidenceIdentity(Session, Initial);
        Assert.True(Historical(identity, Initial, Session with { }, true));
        Assert.True(Historical(identity, Initial, Session, false));
        Assert.True(Historical(identity, Initial, null, true));
        var count = 0;
        Assert.True(DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, identity,
            () => Initial, () => ++count == 1 ? Session : Session with { }, () => true));
    }

    [Fact]
    public void MissingIdentityAndStickyHistoryRemainConservativeButNoEvidenceIsNotHistorical()
    {
        Assert.True(Historical(null, Initial, Session, true));
        Assert.False(DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, false, null,
            () => Initial, () => null, () => false));
        Assert.True(DiagnosticEvidenceIdentity.IsHistoricalAtPreview(true, true, new(Session, Initial),
            () => Initial, () => Session, () => true));
    }

    private static bool Historical(DiagnosticEvidenceIdentity? identity, long revision, ConnectionEndpoint? current, bool connected) =>
        DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, identity, () => revision, () => current, () => connected);
}
