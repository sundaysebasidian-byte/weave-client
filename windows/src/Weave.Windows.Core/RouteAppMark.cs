using System.Globalization;
using System.Text;

namespace Weave.Windows.Core;

internal static class RouteAppMark
{
    // Decorative initials only. Never inspect files, processes or path metadata to
    // invent an application identity. The full rule name remains the accessible label.
    internal static string From(string? process)
    {
        if (string.IsNullOrEmpty(process)) return "▦";
        var stem = process.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) ? process[..^4] : process;
        // A damaged legacy record should still render, even if its UTF-16 is ill-formed.
        try { stem = stem.Normalize(NormalizationForm.FormC); } catch (ArgumentException) { return "▦"; }
        Rune? first = null, second = null;
        bool boundary = false;
        foreach (var c in stem.EnumerateRunes())
        {
            if (!Rune.IsLetterOrDigit(c))
            {
                if (first is not null && Rune.GetUnicodeCategory(c) is not (UnicodeCategory.NonSpacingMark or UnicodeCategory.SpacingCombiningMark or UnicodeCategory.EnclosingMark))
                    boundary = true;
                continue;
            }
            var initial = Rune.ToUpperInvariant(c);
            if (first is null) first = initial;
            else if (boundary) { second = initial; break; }
            else second ??= initial;
            boundary = false;
        }
        return first is null ? "▦" : first.Value.ToString() + second?.ToString();
    }
}
