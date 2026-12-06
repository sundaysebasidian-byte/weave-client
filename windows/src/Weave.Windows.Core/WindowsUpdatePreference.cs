namespace Weave.Windows.Core;

/// <summary>Per-profile policy; read failures do not secretly allow background network traffic.</summary>
internal sealed class WindowsUpdatePreference(string path, TimeProvider clock)
{
    private long? _lastProbe;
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

    internal bool CanProbeAutomatically => Enabled &&
        (_lastProbe is not long last || clock.GetElapsedTime(last) >= Interval);
    internal void RecordProbe() => _lastProbe = clock.GetTimestamp();
}
