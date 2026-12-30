namespace Weave.Windows.Core;

/// <summary>One saved DNS selection; the value can be a legacy invalid draft.
/// Inactive custom values are not used for connection validation.</summary>
internal readonly record struct DnsPreferenceSelection(int Profile, string Endpoint);

/// <summary>Keep edited invalid active values out of durable preferences while
/// retaining historical inactive/invalid data and independent preference saves.
/// Connection validation shares the exact local/broker parser.</summary>
internal static class DnsPreferenceDraft
{
    internal static bool CanConnect(int profile, string? text) =>
        profile != (int)DnsProfile.Custom || MihomoConfigBuilder.IsSupportedCustomDnsEndpoint(text?.Trim());

    internal static DnsPreferenceSelection ForStorage(int profile, string? draft, DnsPreferenceSelection saved)
    {
        var text = draft?.Trim() ?? "";
        var valid = MihomoConfigBuilder.IsSupportedCustomDnsEndpoint(text);
        // A rejected active draft cannot replace either component of the saved
        // pair; an earlier inactive mode remains inactive, even at window close.
        if (profile == (int)DnsProfile.Custom && !valid) return saved;
        // Inactive old invalid text is not a validation failure and need not be
        // rewritten solely because automatic comparison uses a trimmed view.
        if (!valid && text == saved.Endpoint.Trim()) return new(profile, saved.Endpoint);
        return new(profile, text);
    }
}
