using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class DiagnosticSummarySnapshotTests : IDisposable
{
    private readonly string _folder = Directory.CreateTempSubdirectory("weave-report-test-").FullName;
    private static readonly DateTimeOffset Completed = new(2026, 12, 25, 23, 0, 0, TimeSpan.FromHours(8));
    private static readonly DateTimeOffset Previewed = Completed.AddMinutes(3);

    [Fact]
    public void CompletedSnapshotCarriesActualAndPreviewTimeInUtcAndNeverRawValues()
    {
        var snapshot = Capture();
        Assert.Contains("diagnostic summary v2", snapshot.Text);
        Assert.Contains("historical_scope=at_preview", snapshot.Text);
        Assert.Contains("completed_at_utc=2026-12-25T15:00:00.0000000Z", snapshot.Text);
        Assert.Contains("previewed_at_utc=2026-12-25T15:03:00.0000000Z", snapshot.Text);
        Assert.Contains("historical=False", snapshot.Text);
        Assert.Contains("run_state=Completed", snapshot.Text);
        Assert.Contains("failure=Dns", snapshot.Text);
        Assert.DoesNotContain("private", snapshot.Text);
        Assert.DoesNotContain("198.51.100.27", snapshot.Text);
        Assert.DoesNotContain("secret", snapshot.Text);
    }

    [Theory]
    [InlineData(DiagnosticRunState.NotRun)]
    [InlineData(DiagnosticRunState.Running)]
    [InlineData(DiagnosticRunState.Incomplete)]
    public void UnfinishedCaptureNeverClaimsCompletionEvenIfCallerHasAnOldTimestamp(DiagnosticRunState state)
    {
        var snapshot = DiagnosticSafeSummary.Capture(Array.Empty<ProbeResult>(), false, state, Completed, Previewed);
        Assert.Contains("completed_at_utc=unknown", snapshot.Text);
        Assert.Contains($"run_state={state}", snapshot.Text);
    }

    [Fact]
    public void MissingCompletionClockIsNotInvented()
    {
        var snapshot = DiagnosticSafeSummary.Capture(Array.Empty<ProbeResult>(), true,
            DiagnosticRunState.Completed, null, Previewed);
        Assert.Contains("completed_at_utc=unknown", snapshot.Text);
        Assert.Contains("historical=True", snapshot.Text);
    }

    [Fact]
    public void PreviewAndSavedBytesRemainExactlyTheSameAfterRowsAndConnectionChange()
    {
        var rows = new List<ProbeResult> { new("Google", "old-private", 13, 204) };
        var snapshot = DiagnosticSafeSummary.Capture(rows, false, DiagnosticRunState.Completed, Completed, Previewed);
        var frozen = Encoding.UTF8.GetBytes(snapshot.Text);
        rows.Clear();
        rows.Add(new("Google", "new-private", 41, Failure: ProbeFailure.Dns));
        var later = DiagnosticSafeSummary.Capture(rows, true, DiagnosticRunState.Incomplete, null, Previewed.AddMinutes(1));
        Assert.NotEqual(snapshot.Text, later.Text);
        Assert.Contains("Google: VERIFIED; http=204; ms=13", snapshot.Text);
        Assert.Contains("historical=False", snapshot.Text);
        Assert.Contains("historical=True", later.Text);
        var path = Path.Combine(_folder, "report.txt");
        snapshot.SaveNew(path);
        Assert.Equal(frozen, File.ReadAllBytes(path));
        Assert.Equal(new[] { path }, Directory.GetFiles(_folder));
    }

    [Fact]
    public void ExistingDestinationIsNeverReplaced()
    {
        var path = Path.Combine(_folder, "existing.txt");
        byte[] old = [0, 1, 2, 255];
        File.WriteAllBytes(path, old);
        Assert.ThrowsAny<IOException>(() => Capture().SaveNew(path));
        Assert.Equal(old, File.ReadAllBytes(path));
        Assert.Equal(new[] { path }, Directory.GetFiles(_folder));
    }

    [Fact]
    public void LockedExistingDestinationIsNeverReplaced()
    {
        var path = Path.Combine(_folder, "locked.txt");
        byte[] old = [7, 8, 9];
        File.WriteAllBytes(path, old);
        using (File.Open(path, FileMode.Open, FileAccess.Read, FileShare.None))
        {
            var error = Record.Exception(() => Capture().SaveNew(path));
            Assert.True(error is IOException or UnauthorizedAccessException);
        }
        Assert.Equal(old, File.ReadAllBytes(path));
        Assert.Equal(new[] { path }, Directory.GetFiles(_folder));
    }

    [Fact]
    public void MissingParentIsNotCreated()
    {
        var dir = Path.Combine(_folder, "missing");
        Assert.ThrowsAny<IOException>(() => Capture().SaveNew(Path.Combine(dir, "report.txt")));
        Assert.False(Directory.Exists(dir));
        Assert.Empty(Directory.GetFiles(_folder));
    }

    [Fact]
    public void TargetAppearingAfterStageVerificationIsNotReplaced()
    {
        var path = Path.Combine(_folder, "appeared.txt");
        byte[] other = [11, 22, 33];
        var snapshot = Capture();
        var staged = false;
        Assert.ThrowsAny<IOException>(() => snapshot.SaveNew(path, CancellationToken.None, () =>
        {
            var pending = Assert.Single(Directory.GetFiles(_folder, "*.pending"));
            Assert.Equal(Encoding.UTF8.GetBytes(snapshot.Text), File.ReadAllBytes(pending));
            staged = true;
            File.WriteAllBytes(path, other);
        }));
        Assert.True(staged);
        Assert.Equal(other, File.ReadAllBytes(path));
        Assert.Equal(new[] { path }, Directory.GetFiles(_folder));
    }

    [Fact]
    public void CancellationAtVerifiedPrecommitBoundaryLeavesNoDestination()
    {
        var path = Path.Combine(_folder, "canceled.txt");
        var snapshot = Capture();
        using var cancellation = new CancellationTokenSource();
        var staged = false;
        Assert.Throws<OperationCanceledException>(() => snapshot.SaveNew(path, cancellation.Token, () =>
        {
            var pending = Assert.Single(Directory.GetFiles(_folder, "*.pending"));
            Assert.Equal(Encoding.UTF8.GetBytes(snapshot.Text), File.ReadAllBytes(pending));
            staged = true;
            cancellation.Cancel();
        }));
        Assert.True(staged);
        Assert.False(File.Exists(path));
        Assert.Empty(Directory.GetFiles(_folder));
    }

    [Fact]
    public void ExistingDirectoryCannotBecomeAReport()
    {
        var path = Directory.CreateDirectory(Path.Combine(_folder, "directory.txt")).FullName;
        var marker = Path.Combine(path, "keep.txt");
        File.WriteAllText(marker, "prior data");
        var error = Record.Exception(() => Capture().SaveNew(path));
        Assert.True(error is IOException or UnauthorizedAccessException);
        Assert.Equal("prior data", File.ReadAllText(marker));
        Assert.Empty(Directory.GetFiles(_folder));
    }

    [Fact]
    public void CancellationBeforeWritingAndInvalidFilenameLeaveNoFiles()
    {
        var path = Path.Combine(_folder, "report.txt");
        Assert.Throws<OperationCanceledException>(() => Capture().SaveNew(path, new CancellationToken(true)));
        Assert.Throws<ArgumentException>(() => Capture().SaveNew(Path.Combine(_folder, "no.txt.exe")));
        Assert.Empty(Directory.GetFiles(_folder));
    }

    private static DiagnosticSummarySnapshot Capture() => DiagnosticSafeSummary.Capture(
        new[] {
            new ProbeResult("代理出口 IPv4", "198.51.100.27"),
            new ProbeResult("Google", "private.example/password=secret", 12, Failure: ProbeFailure.Dns),
            new ProbeResult("private-node", "https://private-subscription/?token=secret"),
        }, false, DiagnosticRunState.Completed, Completed, Previewed);

    public void Dispose() => Directory.Delete(_folder, recursive: true);
}
