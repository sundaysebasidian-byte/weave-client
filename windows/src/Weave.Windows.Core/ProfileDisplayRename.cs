using System.Globalization;
using System.Text;

namespace Weave.Windows.Core;

// Display-name-only operation, separate from subscription fetching/editing.
// Historical named clipboard records used the name itself as part of their
// replacement identity; do not silently change that matching policy.
internal static class ProfileDisplayRename
{
    private static readonly UTF8Encoding Utf8 = new(false, true);

    internal static bool CanRename(SubscriptionRecord record) =>
        !string.IsNullOrWhiteSpace(record.Id) && !string.IsNullOrWhiteSpace(record.Source) &&
        record.Source != AnonymousClipboardImport.ManualSource;

    internal static bool TryNormalize(string? value, out string name)
    {
        name = "";
        if (value is null || value.Length > 64) return false;
        try { _ = Utf8.GetByteCount(value); }
        catch (EncoderFallbackException) { return false; }
        foreach (var rune in value.EnumerateRunes())
            if (Rune.GetUnicodeCategory(rune) is UnicodeCategory.Control or UnicodeCategory.Format)
                return false;
        name = value.Trim();
        return name.Length != 0;
    }

    internal const string InvalidName = "请输入 1–64 个字符的订阅名称，不含控制字符。";
    internal const string LegacyIdentity = "旧版命名粘贴订阅的名称用于识别替换对象。请使用原有编辑功能并确认替换，而不是单独重命名。";
}

internal readonly record struct ProfileDisplayRenameReceipt(bool Changed, ArchivePresentation Presentation);
