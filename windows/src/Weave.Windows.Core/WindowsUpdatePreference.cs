using System.Buffers.Binary;

namespace Weave.Windows.Core;

/// <summary>Per-profile policy; read failures do not secretly allow background network traffic.</summary>
internal sealed class WindowsUpdatePreference(string path, TimeProvider clock)
{
    private const string ProbeSuffix = ".last-probe";
    private long? _lastProbe;
    // Zero is a new profile. A null value means the saved state could not be verified.
    private long? _lastProbeUtc = LoadLastProbe(path + ProbeSuffix);
    internal static readonly TimeSpan Interval = TimeSpan.FromHours(12);
    internal bool Enabled { get; private set; } = Load(path);

    private static bool Load(string path)
    {
        try
        {
            using var input = File.OpenRead(path);
            return input.Length == 1 && input.ReadByte() == '1';
        }
        catch (FileNotFoundException) { return true; }
        catch (DirectoryNotFoundException) { return true; }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return false; }
    }

    internal void SetEnabled(bool enabled)
    {
        if (Enabled == enabled) return;
        AtomicFile.WriteAllBytes(path, enabled ? "1"u8 : "0"u8);
        Enabled = enabled;
    }

    internal bool CanProbeAutomatically
    {
        get
        {
            if (!Enabled || _lastProbeUtc is not long previous) return false;
            if (_lastProbe is long last) return clock.GetElapsedTime(last) >= Interval;

            var now = clock.GetUtcNow().Ticks;
            return previous == 0 || previous > now || now - previous >= Interval.Ticks;
        }
    }

    internal bool ReserveProbe(bool manual)
    {
        if (!manual && !CanProbeAutomatically) return false;

        var now = clock.GetUtcNow().Ticks;
        // Across launches the wall clock is the only reference. Re-anchor a backwards
        // correction without making an additional automatic request.
        var clockWentBack = !manual && _lastProbe is null && _lastProbeUtc > now;
        Span<byte> bytes = stackalloc byte[sizeof(long)];
        BinaryPrimitives.WriteInt64LittleEndian(bytes, now);
        try
        {
            AtomicFile.WriteAllBytes(path + ProbeSuffix, bytes);
            _lastProbeUtc = now;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            if (!manual) return false;
        }
        _lastProbe = clock.GetTimestamp();
        return !clockWentBack;
    }

    private static long? LoadLastProbe(string path)
    {
        try
        {
            using var input = File.OpenRead(path);
            Span<byte> bytes = stackalloc byte[sizeof(long)];
            if (input.Length != bytes.Length) return null;
            input.ReadExactly(bytes);
            var ticks = BinaryPrimitives.ReadInt64LittleEndian(bytes);
            return ticks > 0 && ticks <= DateTimeOffset.MaxValue.Ticks ? ticks : null;
        }
        catch (FileNotFoundException) { return 0; }
        catch (DirectoryNotFoundException) { return 0; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return null; }
    }
}
