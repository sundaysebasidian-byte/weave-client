using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Weave.Windows.Core;

public sealed record ProxyRegistryBackup(int? Enabled, string? Server, string? Bypass, string OwnedServer);

// A missing value and a present value of an unsupported kind are NOT the
// same. Do not preserve a projection that would lose the original registry
// type or expand variables. The encrypted backup wire format stays unchanged.
// Exact Microsoft.Win32 registry kind codes, passed from the Windows adapter.
// Keep the portable policy independent of Windows-only platform annotations;
// values not among standard String/DWord remain foreign.
internal enum ProxyRegistryRawKind
{
    None = -1, Unknown = 0, String = 1, ExpandString = 2, Binary = 3,
    DWord = 4, MultiString = 7, QWord = 11,
}
internal enum ProxyRegistryFieldKind { Missing, DWord, String, Unsupported }
internal readonly record struct ProxyRegistryField
{
    internal ProxyRegistryFieldKind Kind { get; }
    internal int? Number { get; }
    internal string? Text { get; }
    private ProxyRegistryField(ProxyRegistryFieldKind kind, int? number = null, string? text = null) =>
        (Kind, Number, Text) = (kind, number, text);
    internal static ProxyRegistryField Missing => default;
    internal static ProxyRegistryField Unsupported => new(ProxyRegistryFieldKind.Unsupported);
    internal static ProxyRegistryField DWord(int number) => new(ProxyRegistryFieldKind.DWord, number);
    internal static ProxyRegistryField String(string text) => new(ProxyRegistryFieldKind.String, text: text);
}
internal readonly record struct ProxyRegistrySnapshot(ProxyRegistryField Enabled, ProxyRegistryField Server, ProxyRegistryField Bypass);

// Pure reader contract; delegates hide the platform APIs so missing, unsupported
// and an observed concurrent change can be tested without a registry.
internal static class ProxyRegistryRead
{
    internal static ProxyRegistryField Field(Func<bool> exists, Func<ProxyRegistryRawKind> kind, Func<object?> readRaw)
    {
        if (!exists())
        {
            if (exists()) throw Changed();
            return ProxyRegistryField.Missing;
        }
        var before = kind();
        if (before is not (ProxyRegistryRawKind.DWord or ProxyRegistryRawKind.String))
        {
            if (kind() != before) throw Changed();
            // An ExpandString can expand to our sentinel. Never read/compare
            // that projection; it is foreign even if the visible string matches.
            return ProxyRegistryField.Unsupported;
        }
        var raw = readRaw();
        if (kind() != before) throw Changed();
        if (before == ProxyRegistryRawKind.DWord && raw is int value) return ProxyRegistryField.DWord(value);
        if (before == ProxyRegistryRawKind.String && raw is string text) return ProxyRegistryField.String(text);
        // Existence/kind and returned value disagree. This is not a missing
        // baseline and cannot justify discarding an existing recovery record.
        throw Changed();
    }

    private static IOException Changed() => new(L.T("读取过程中系统代理设置发生变化，无法安全确认原值。请重新连接。"));
}

public static class ProxyRegistryRecovery
{
    // Legacy pure projection kept for existing callers/tests that already own a
    // single immutable snapshot. The Windows registry adapter uses ApplyCurrent.
    public static void Apply(ProxyRegistryBackup original, int? enabled, string? server, string? bypass,
        string ownedBypass, Action<int?> restoreEnabled, Action<string?> restoreBypass, Action<string?> restoreServer)
    {
        if (!string.Equals(server, original.OwnedServer, StringComparison.Ordinal)) return;
        if (enabled == 1) restoreEnabled(original.Enabled);
        if (bypass == ownedBypass) restoreBypass(original.Bypass);
        restoreServer(original.Server);
    }

    internal static bool IsOwnedServer(string? value)
    {
        const string prefix = "127.0.0.1:";
        if (value is null || !value.StartsWith(prefix, StringComparison.Ordinal)) return false;
        var text = value.AsSpan(prefix.Length);
        return text.Length is >= 1 and <= 5 && int.TryParse(text, NumberStyles.None, CultureInfo.InvariantCulture, out var port) &&
            port is >= 1 and <= 65535 && text.SequenceEqual(port.ToString(CultureInfo.InvariantCulture));
    }

    internal static ProxyRegistryBackup CaptureForEnable(ProxyRegistrySnapshot snapshot, string ownedServer)
    {
        if (!IsOwnedServer(ownedServer)) throw new InvalidDataException(L.T("系统代理恢复记录无效"));
        if (snapshot.Enabled.Kind is not (ProxyRegistryFieldKind.Missing or ProxyRegistryFieldKind.DWord) ||
            snapshot.Server.Kind is not (ProxyRegistryFieldKind.Missing or ProxyRegistryFieldKind.String) ||
            snapshot.Bypass.Kind is not (ProxyRegistryFieldKind.Missing or ProxyRegistryFieldKind.String))
            throw new InvalidOperationException(L.T("W-P03：现有系统代理值类型无法无损恢复，本次未写入新的系统代理。请先在 Windows 代理设置中核对。"));
        return new(snapshot.Enabled.Number, snapshot.Server.Text, snapshot.Bypass.Text, ownedServer);
    }

    private static readonly JsonSerializerOptions BackupJson = new()
    {
        AllowDuplicateProperties = false,
        RespectRequiredConstructorParameters = true,
        RespectNullableAnnotations = true,
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
    };

    // Historical backups already serialize all four fields (including null).
    // Reject malformed/missing fields or a noncanonical owned address instead
    // of treating unknown prior values as absent and deleting real settings.
    internal static ProxyRegistryBackup ParseBackup(ReadOnlySpan<byte> bytes)
    {
        try
        {
            var backup = JsonSerializer.Deserialize<ProxyRegistryBackup>(bytes, BackupJson);
            if (backup is null || !IsOwnedServer(backup.OwnedServer))
                throw new InvalidDataException(L.T("系统代理恢复记录无效"));
            return backup;
        }
        catch (JsonException) { throw new InvalidDataException(L.T("系统代理恢复记录无效")); }
    }

    // Re-read before every ordered restore. Once another owner is observed,
    // stop; independently changed enable/bypass values are left untouched.
    // Server remains our ownership sentinel until every earlier restore returns.
    // A failed read/write propagates so the encrypted record remains for retry.
    // This is best-effort revalidation, not a cross-process registry CAS.
    internal static void ApplyCurrent(ProxyRegistryBackup original, Func<ProxyRegistrySnapshot> read,
        string ownedBypass, Action<int?> restoreEnabled, Action<string?> restoreBypass, Action<string?> restoreServer)
    {
        if (!IsOwnedServer(original.OwnedServer)) throw new InvalidDataException(L.T("系统代理恢复记录无效"));
        var owned = ProxyRegistryField.String(original.OwnedServer);
        var current = read();
        if (current.Server != owned) return;
        if (current.Enabled == ProxyRegistryField.DWord(1)) restoreEnabled(original.Enabled);
        current = read();
        if (current.Server != owned) return;
        if (current.Bypass == ProxyRegistryField.String(ownedBypass)) restoreBypass(original.Bypass);
        current = read();
        if (current.Server != owned) return;
        restoreServer(original.Server);
    }
}
