namespace Weave.Windows.Core;

/// <summary>When to try again after the core stopped by itself, or after a start that nobody was there to repeat.</summary>
internal sealed class ConnectionRetry(TimeProvider clock)
{
    private static readonly int[] Seconds = [2, 5, 15, 30, 60];
    // A core that keeps failing shortly after it started must not be restarted forever.
    private static readonly TimeSpan Stable = TimeSpan.FromMinutes(5);
    private int _used;
    private long? _connectedAt;

    /// <summary>Null when it is time to give up.</summary>
    internal TimeSpan? Next()
    {
        if (_connectedAt is { } since && clock.GetElapsedTime(since) >= Stable) _used = 0;
        _connectedAt = null;
        return _used < Seconds.Length ? TimeSpan.FromSeconds(Seconds[_used++]) : null;
    }

    internal void Connected() => _connectedAt = clock.GetTimestamp();

    internal void Reset()
    {
        _used = 0;
        _connectedAt = null;
    }

    /// <summary>A refused configuration or a missing core stays refused, so only a person can change it.</summary>
    internal static bool Helps(Exception error, bool timedOut)
    {
        // Broker startup used to wrap an explicit invalid-profile or denied
        // installation inside IOException, making deterministic failures retry
        // five times. Inspect known typed causes before the transport wrapper.
        for (Exception? cause = error; cause is not null; cause = cause.InnerException)
        {
            if (cause is TimeoutException) return true;
            if (cause is BrokerRequestException broker) return broker.Code != "invalid-profile";
            if (cause is FileNotFoundException or DirectoryNotFoundException or InvalidDataException or UnauthorizedAccessException
                or System.Security.SecurityException or ArgumentException) return false;
            if (cause is OperationCanceledException) return timedOut;
        }
        return error is IOException or System.Net.Http.HttpRequestException or System.Net.Sockets.SocketException;
    }
}

/// <summary>Counts time that the computer spends asleep, so the wall clock decides.</summary>
internal sealed class TimedDisconnect(TimeProvider clock)
{
    internal static readonly int[] Minutes = [30, 60, 120];

    internal DateTimeOffset? At { get; private set; }
    internal bool Due => At is { } at && clock.GetUtcNow() >= at;
    /// <summary>At most a minute: a timer does not advance during sleep.</summary>
    internal TimeSpan NextLook => At is not { } at ? Timeout.InfiniteTimeSpan
        : TimeSpan.FromSeconds(Math.Clamp((at - clock.GetUtcNow()).TotalSeconds, 1, 60));

    internal void Set(int minutes) => At = clock.GetUtcNow().AddMinutes(minutes);
    internal void Clear() => At = null;
}

/// <summary>The value under Windows' own "Run" key, and the switch that Task Manager keeps for it.</summary>
internal static class SignInStart
{
    internal const string Argument = "--background";

    internal static string Command(string executable) => $"\"{executable}\" {Argument}";

    internal static string? Executable(string? command) =>
        command is not null && command.StartsWith('"') && command.IndexOf('"', 1) is > 1 and var end ? command[1..end] : null;

    /// <summary>Every version is installed in a folder of its own, so the entry follows the version that runs.</summary>
    internal static bool Outdated(string? command, string executable, Func<string, bool> exists) =>
        Executable(command) is { } stored && !stored.Equals(executable, StringComparison.OrdinalIgnoreCase) &&
        (!exists(stored) || SameInstallation(stored, executable));

    private static bool SameInstallation(string left, string right) => Folder(left) is { Length: > 0 } folder &&
        folder.Equals(Folder(right), StringComparison.OrdinalIgnoreCase);

    private static string? Folder(string path)
    {
        var parts = path.Split('\\');
        return parts.Length < 4 ? null : string.Join('\\', parts[..^2]);
    }

    /// <summary>Task Manager stores an odd first byte when the user turned the entry off there.</summary>
    internal static bool Approved(byte[]? state) => state is not { Length: > 0 } || (state[0] & 1) == 0;
}
