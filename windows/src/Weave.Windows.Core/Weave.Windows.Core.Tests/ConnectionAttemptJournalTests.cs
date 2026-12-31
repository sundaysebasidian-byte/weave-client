using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class ConnectionAttemptJournalTests : IDisposable
{
    private readonly string _root = Path.Combine(Path.GetTempPath(), "weave-last-attempt-" + Guid.NewGuid().ToString("N"));
    private string Pathname => Path.Combine(_root, "receipt.json");
    private sealed class Clock : TimeProvider
    {
        internal DateTimeOffset Now = new(2027, 1, 1, 8, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
        public override long GetTimestamp() => Now.Ticks;
        public override long TimestampFrequency => TimeSpan.TicksPerSecond;
    }

    [Fact]
    public void ExactAttemptSurvivesReopenAndCopiesOnlyTypedFields()
    {
        var clock = new Clock();
        var journal = new ConnectionAttemptJournal(Pathname, clock);
        long owner = journal.Begin(RoutingMode.Rule, true);
        clock.Now += TimeSpan.FromSeconds(2);
        journal.Progress(owner, ConnectionAttemptPhase.ServiceStart);
        clock.Now += TimeSpan.FromMilliseconds(123);
        var wrapped = new IOException("synthetic private address or token", new BrokerRequestException("timeout", CoreReadinessStage.TunIpv4Address));
        var evidence = ConnectionAttemptJournal.Classify(wrapped);
        journal.Finish(owner, ConnectionAttemptOutcome.Failed, evidence.Failure, evidence.Readiness, ConnectionRecoveryKind.Complete);
        var actual = Assert.IsType<ConnectionAttemptSnapshot>(new ConnectionAttemptJournal(Pathname, clock).Latest());
        Assert.Equal(ConnectionAttemptPhase.ServiceStart, actual.Phase);
        Assert.Equal(ConnectionFailureKind.ServiceTimeout, actual.Failure);
        Assert.Equal(CoreReadinessStage.TunIpv4Address, actual.Readiness);
        Assert.Equal(ConnectionRecoveryKind.Complete, actual.Recovery);
        Assert.Equal(2123, actual.ElapsedMs);
        Assert.Equal(actual, journal.Latest());
        string raw = File.ReadAllText(Pathname);
        Assert.DoesNotContain("private address", raw);
        Assert.DoesNotContain("token", raw);
        string exported = ConnectionAttemptText.Format(actual);
        Assert.DoesNotContain("private address", exported);
        Assert.DoesNotContain("token", exported);
        using var parsed = JsonDocument.Parse(raw);
        Assert.Equal(12, parsed.RootElement.EnumerateObject().Count());
        Assert.Equal(2, parsed.RootElement.GetProperty("Schema").GetInt32());
        Assert.True(parsed.RootElement.GetProperty("SystemProxy").GetBoolean());
        Assert.Equal("ServiceTimeout", parsed.RootElement.GetProperty("Failure").GetString());
    }

    [Fact]
    public void StaleCompletionAndClearCannotRepopulateNewerReceipt()
    {
        var journal = new ConnectionAttemptJournal(Pathname);
        var old = journal.Begin(RoutingMode.Rule, true);
        var current = journal.Begin(RoutingMode.Global, false);
        journal.Progress(old, ConnectionAttemptPhase.HealthCheck);
        journal.Finish(old, ConnectionAttemptOutcome.Reachable);
        Assert.Equal(ConnectionAttemptOutcome.Running, journal.Latest()!.Outcome);
        journal.Progress(current, ConnectionAttemptPhase.SystemProxy);
        Assert.True(journal.Clear());
        journal.Finish(current, ConnectionAttemptOutcome.Failed);
        Assert.Null(journal.Latest());
        Assert.Null(new ConnectionAttemptJournal(Pathname).Latest());
        Assert.False(File.Exists(Pathname));
        var following = journal.Begin(RoutingMode.Direct, false);
        journal.Finish(following, ConnectionAttemptOutcome.ProxyUnconfirmed);
        Assert.Equal(ConnectionAttemptOutcome.ProxyUnconfirmed, journal.Latest()!.Outcome);
        journal.Finish(following, ConnectionAttemptOutcome.Reachable);
        Assert.Equal(ConnectionAttemptOutcome.ProxyUnconfirmed, journal.Latest()!.Outcome);
    }

    [Fact]
    public void CorruptOrNonSchemaInputsAreNotTrustedNorAutomaticallyRemoved()
    {
        var journal = new ConnectionAttemptJournal(Pathname);
        journal.Begin(RoutingMode.Rule, true);
        string valid = File.ReadAllText(Pathname);
        foreach (string invalid in new[]
        {
            "", "[]", valid.Replace("\"Schema\":2", "\"Schema\":2,\"Schema\":2"),
            valid.Replace("\"Schema\":2", "\"Secret\":\"synthetic-token\""),
            valid.Replace("\"Phase\":\"Preflight\"", "\"Phase\":\"forbidden.example\""),
            valid.Replace("\"Tun\":true", "\"Tun\":\"true\""),
            valid.Replace("\"Mode\":\"Rule\"", "\"Mode\":900"),
            valid.Replace("\"ElapsedMs\":0", "\"ElapsedMs\":-1"),
            valid.Replace("\"Schema\":2", "\"Schema\":1"), // schema1 must not contain SystemProxy
            valid.Replace(",\"SystemProxy\":true", ""), // schema2 requires it
            valid.Replace("\"SystemProxy\":true", "\"SystemProxy\":\"true\""),
            new string('x', 2049)
        })
        {
            File.WriteAllText(Pathname, invalid);
            Assert.Null(new ConnectionAttemptJournal(Pathname).Latest());
            Assert.Equal(invalid, File.ReadAllText(Pathname));
        }
        File.WriteAllText(Pathname, valid);
        Assert.NotNull(new ConnectionAttemptJournal(Pathname).Latest());
    }

    [Fact]
    public void LegacySchemaAndFourCaptureModesRetainTruthfulScope()
    {
        var journal = new ConnectionAttemptJournal(Pathname);
        journal.Begin(RoutingMode.Rule, true);
        var v1 = File.ReadAllText(Pathname).Replace("\"Schema\":2", "\"Schema\":1").Replace(",\"SystemProxy\":true", "");
        File.WriteAllText(Pathname, v1);
        var legacy = Assert.IsType<ConnectionAttemptSnapshot>(new ConnectionAttemptJournal(Pathname).Latest());
        Assert.Equal(1, legacy.Schema); Assert.True(legacy.SystemProxy);
        foreach (var mode in Enumerable.Range(0, 4).Select(ConnectionCapture.FromIndex))
        {
            var owner = journal.Begin(RoutingMode.Global, mode.Tun, mode.SystemProxy);
            journal.Finish(owner, ConnectionAttemptOutcome.Reachable);
            var read = Assert.IsType<ConnectionAttemptSnapshot>(new ConnectionAttemptJournal(Pathname).Latest());
            Assert.Equal(mode, new ConnectionCapture(read.Tun, read.SystemProxy));
            Assert.Contains(L.T(mode.ScopeKey), ConnectionAttemptText.Format(read));
        }
    }

    [Fact]
    public void StorageFailureCannotBreakAConnectionAndKeepsMemoryEvidence()
    {
        Directory.CreateDirectory(_root);
        var blocking = Path.Combine(_root, "existing-file");
        File.WriteAllText(blocking, "unrelated synthetic");
        var journal = new ConnectionAttemptJournal(Path.Combine(blocking, "receipt.json"));
        var owner = journal.Begin(RoutingMode.Global, false);
        journal.Progress(owner, ConnectionAttemptPhase.ScreenNodes);
        journal.Finish(owner, ConnectionAttemptOutcome.ProxyUnconfirmed);
        Assert.Equal(ConnectionAttemptOutcome.ProxyUnconfirmed, journal.Latest()!.Outcome);
        Assert.Equal("unrelated synthetic", File.ReadAllText(blocking));
    }

    [Fact]
    public void ReadinessCodesAreClosedAndExistingPlainTimeoutRemainsCompatible()
    {
        foreach (var stage in Enum.GetValues<CoreReadinessStage>())
            Assert.Equal(stage, ReadinessEvidence.Decode([ReadinessEvidence.Encode(stage)]));
        Assert.Equal(CoreReadinessStage.Unknown, ReadinessEvidence.Decode(null));
        Assert.Equal(CoreReadinessStage.Unknown, ReadinessEvidence.Decode(["readiness-stage-v1:0"]));
        Assert.Equal(CoreReadinessStage.Unknown, ReadinessEvidence.Decode(["readiness-stage-v1:MixedProxy", "other"]));
        Assert.Equal(CoreReadinessStage.Unknown, ReadinessEvidence.Decode(["readiness-stage-v1:private.example"]));
        Assert.Equal(CoreReadinessStage.Unknown, ReadinessEvidence.Decode(["readiness-stage-v1:mixedproxy"]));
        var local = new CoreReadinessTimeoutException(CoreReadinessStage.MixedProxy, new OperationCanceledException("not exported"));
        Assert.Equal((ConnectionFailureKind.Timeout, CoreReadinessStage.MixedProxy), ConnectionAttemptJournal.Classify(local));
        Assert.True(ConnectionRetry.Helps(local, false));
        Assert.False(ConnectionRetry.Helps(new IOException("wrapper", new BrokerRequestException("invalid-profile")), false));
        Assert.False(ConnectionRetry.Helps(new IOException("wrapper", new InvalidDataException("invalid")), true));
        Assert.False(ConnectionRetry.Helps(new IOException("wrapper", new UnauthorizedAccessException()), false));
        Assert.True(ConnectionRetry.Helps(new IOException("wrapper", new BrokerRequestException("timeout")), false));
        Assert.True(ConnectionRetry.Helps(new IOException("wrapper", new BrokerRequestException("core-unavailable")), false));
    }

    public void Dispose()
    {
        if (Directory.Exists(_root)) Directory.Delete(_root, recursive: true);
    }
}
