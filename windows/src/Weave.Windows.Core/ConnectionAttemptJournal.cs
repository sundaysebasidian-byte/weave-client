using System.Text.Json;
using System.Text.Json.Serialization;

namespace Weave.Windows.Core;

internal enum ConnectionAttemptPhase { Preflight, RetirePrevious, ScreenNodes, ServiceAdmission, ServiceStart, LocalValidate, LocalStart, SystemProxy, HealthCheck }
internal enum ConnectionAttemptOutcome { Running, Reachable, ProxyUnconfirmed, TunUnconfirmed, NetworkUnconfirmed, Failed, CancelledOrDeadline }
internal enum ConnectionFailureKind { None, Configuration, Access, MissingCore, Timeout, Io, ServiceProfile, ServiceTimeout, ServiceQuery, ServiceUnavailable, Network, Unexpected }
internal enum ConnectionRecoveryKind { NotNeeded, Complete, ProxyPending, CorePending }
public enum CoreReadinessStage { Unknown, Controller, TunAdapter, ControllerConfiguration, TunIpv4Address, TunIpv6Address, TunConfiguration, ForwardingTunnel, MixedProxy, AdapterChanged }

internal static class ReadinessEvidence
{
    private const string Prefix = "readiness-stage-v1:";
    internal static CoreReadinessStage FromObservation(string stage) => stage switch
    {
        "controller" => CoreReadinessStage.Controller,
        "TUN adapter" => CoreReadinessStage.TunAdapter,
        "controller / TUN configuration" => CoreReadinessStage.ControllerConfiguration,
        "TUN IPv4 address" => CoreReadinessStage.TunIpv4Address,
        "TUN IPv6 address" => CoreReadinessStage.TunIpv6Address,
        "TUN configuration" => CoreReadinessStage.TunConfiguration,
        "forwarding tunnel" => CoreReadinessStage.ForwardingTunnel,
        "mixed proxy" => CoreReadinessStage.MixedProxy,
        "TUN adapter changed" => CoreReadinessStage.AdapterChanged,
        _ => CoreReadinessStage.Unknown
    };
    internal static string Encode(CoreReadinessStage stage) => Prefix + stage;
    internal static CoreReadinessStage Decode(string[]? values)
    {
        if (values is not [var value] || value is null || !value.StartsWith(Prefix, StringComparison.Ordinal))
            return CoreReadinessStage.Unknown;
        return Enum.TryParse<CoreReadinessStage>(value[Prefix.Length..], ignoreCase: false, out var stage) &&
               Enum.IsDefined(stage) && Encode(stage) == value ? stage : CoreReadinessStage.Unknown;
    }
}

internal sealed class CoreReadinessTimeoutException(CoreReadinessStage stage, OperationCanceledException cause)
    : TimeoutException(L.T("核心就绪超时，请在连接事件中查看具体阶段。"), cause)
{
    internal CoreReadinessStage Stage { get; } = stage;
}

// A single local receipt, overwritten only by a new owned attempt. The shape is
// deliberately incapable of storing profile/host/IP/path names or exception text.
internal sealed record ConnectionAttemptSnapshot(
    int Schema, DateTimeOffset Started, DateTimeOffset Updated, long ElapsedMs,
    RoutingMode Mode, bool Tun, ConnectionAttemptPhase Phase, ConnectionAttemptOutcome Outcome,
    ConnectionFailureKind Failure, CoreReadinessStage Readiness, ConnectionRecoveryKind Recovery, bool SystemProxy = true)
{
    internal static bool IsValid(ConnectionAttemptSnapshot? s) =>
        s is { Schema: 1 or 2, ElapsedMs: >= 0 and <= 600000 } && (s.Schema != 1 || s.SystemProxy) &&
        s.Started != default && s.Updated >= s.Started &&
        Enum.IsDefined(s.Mode) && Enum.IsDefined(s.Phase) && Enum.IsDefined(s.Outcome) &&
        Enum.IsDefined(s.Failure) && Enum.IsDefined(s.Readiness) && Enum.IsDefined(s.Recovery);
}

internal sealed class ConnectionAttemptJournal
{
    private const int MaxBytes = 2048;
    private static readonly JsonSerializerOptions Json = new()
    {
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        Converters = { new JsonStringEnumConverter(allowIntegerValues: false) }
    };
    private readonly string _path;
    private readonly TimeProvider _clock;
    private readonly object _gate = new();
    private ConnectionAttemptSnapshot? _latest;
    private long _generation, _start;
    private bool _loaded;
    internal event EventHandler? Changed;
    internal ConnectionAttemptJournal(string path, TimeProvider? clock = null)
    {
        _path = Path.GetFullPath(path);
        _clock = clock ?? TimeProvider.System;
    }

    internal ConnectionAttemptSnapshot? Latest()
    {
        lock (_gate)
        {
            if (!_loaded)
            {
                _loaded = true;
                try
                {
                    if ((File.GetAttributes(_path) & FileAttributes.ReparsePoint) != 0) return null;
                    using var read = new FileStream(_path, FileMode.Open, FileAccess.Read,
                        FileShare.ReadWrite | FileShare.Delete);
                    if (read.Length is <= 0 or > MaxBytes) return null;
                    var bytes = new byte[(int)read.Length];
                    read.ReadExactly(bytes);
                    if (read.ReadByte() != -1) return null;
                    var result = Deserialize(bytes);
                    if (ConnectionAttemptSnapshot.IsValid(result)) _latest = result;
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException or NotSupportedException) { }
            }
            return _latest;
        }
    }

    internal static ConnectionAttemptSnapshot? Deserialize(ReadOnlySpan<byte> bytes)
    {
        if (bytes.Length is <= 0 or > MaxBytes) return null;
        try
        {
            using var parsed = JsonDocument.Parse(bytes.ToArray());
            if (parsed.RootElement.ValueKind != JsonValueKind.Object) return null;
            var names = new HashSet<string>(StringComparer.Ordinal);
            if (parsed.RootElement.EnumerateObject().Any(p => !names.Add(p.Name))) return null;
            if (!parsed.RootElement.TryGetProperty("Schema", out var schema) || schema.ValueKind != JsonValueKind.Number ||
                !schema.TryGetInt32(out var version) ||
                !(version == 1 && names.Count == 11 && !names.Contains("SystemProxy") ||
                  version == 2 && names.Count == 12 && names.Contains("SystemProxy"))) return null;
            var result = JsonSerializer.Deserialize<ConnectionAttemptSnapshot>(bytes, Json);
            return ConnectionAttemptSnapshot.IsValid(result) ? result : null;
        }
        catch (JsonException) { return null; }
    }

    internal long Begin(RoutingMode mode, bool tun, bool systemProxy = true)
    {
        long owner;
        lock (_gate)
        {
            _loaded = true;
            owner = ++_generation;
            _start = _clock.GetTimestamp();
            var utc = _clock.GetUtcNow();
            _latest = new(2, utc, utc, 0, mode, tun, ConnectionAttemptPhase.Preflight,
                ConnectionAttemptOutcome.Running, ConnectionFailureKind.None, CoreReadinessStage.Unknown, ConnectionRecoveryKind.NotNeeded, systemProxy);
            Save();
        }
        Notify();
        return owner;
    }

    internal void Progress(long owner, ConnectionAttemptPhase phase) =>
        Update(owner, snapshot => snapshot with { Phase = phase });
    internal void Finish(long owner, ConnectionAttemptOutcome outcome, ConnectionFailureKind failure = ConnectionFailureKind.None,
        CoreReadinessStage readiness = CoreReadinessStage.Unknown, ConnectionRecoveryKind recovery = ConnectionRecoveryKind.NotNeeded) =>
        Update(owner, snapshot => snapshot with { Outcome = outcome, Failure = failure, Readiness = readiness, Recovery = recovery });

    private void Update(long owner, Func<ConnectionAttemptSnapshot, ConnectionAttemptSnapshot> update)
    {
        lock (_gate)
        {
            if (owner != _generation || _latest is not { Outcome: ConnectionAttemptOutcome.Running } snapshot) return;
            var utc = _clock.GetUtcNow();
            var proposal = update(snapshot) with
            {
                Updated = utc < snapshot.Started ? snapshot.Started : utc,
                ElapsedMs = Math.Clamp((long)_clock.GetElapsedTime(_start).TotalMilliseconds, 0, 600000)
            };
            if (!ConnectionAttemptSnapshot.IsValid(proposal)) return;
            _latest = proposal;
            Save();
        }
        Notify();
    }

    private void Save()
    {
        if (!ConnectionAttemptSnapshot.IsValid(_latest)) return;
        try { AtomicFile.WriteAllBytes(_path, JsonSerializer.SerializeToUtf8Bytes(_latest, Json)); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException or NotSupportedException) { }
    }

    // Explicit clear includes the persisted receipt. A retired attempt cannot
    // repopulate a cleared history; the following connection gets a new owner.
    internal bool Clear()
    {
        lock (_gate)
        {
            try { File.Delete(_path); }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return false; }
            _latest = null; _loaded = true; ++_generation;
        }
        Notify();
        return true;
    }

    private void Notify()
    {
        if (Changed is not { } observers) return;
        foreach (EventHandler observer in observers.GetInvocationList())
            try { observer(this, EventArgs.Empty); }
            catch (Exception e) { System.Diagnostics.Debug.WriteLine("Diagnostic observer: " + e.GetType().Name); }
    }

    internal static (ConnectionFailureKind Failure, CoreReadinessStage Readiness) Classify(Exception error)
    {
        for (Exception? e = error; e is not null; e = e.InnerException)
        {
            if (e is CoreReadinessTimeoutException local) return (ConnectionFailureKind.Timeout, local.Stage);
            if (e is BrokerRequestException broker)
                return (broker.Code switch
                {
                    "invalid-profile" => ConnectionFailureKind.ServiceProfile,
                    "timeout" => ConnectionFailureKind.ServiceTimeout,
                    "query-failed" => ConnectionFailureKind.ServiceQuery,
                    _ => ConnectionFailureKind.ServiceUnavailable
                }, broker.ReadinessStage);
        }
        return (error switch
        {
            InvalidDataException or ArgumentException => ConnectionFailureKind.Configuration,
            UnauthorizedAccessException or System.Security.SecurityException => ConnectionFailureKind.Access,
            FileNotFoundException => ConnectionFailureKind.MissingCore,
            TimeoutException => ConnectionFailureKind.Timeout,
            HttpRequestException => ConnectionFailureKind.Network,
            IOException or System.ComponentModel.Win32Exception => ConnectionFailureKind.Io,
            _ => ConnectionFailureKind.Unexpected
        }, CoreReadinessStage.Unknown);
    }
}
