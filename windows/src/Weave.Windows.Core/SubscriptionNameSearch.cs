using System.Buffers;
using System.Text;

namespace Weave.Windows.Core;

/// <summary>Presentation only: every term must match the displayed subscription name. No source URL, ID or payload is read.</summary>
internal sealed class SubscriptionNameSearch
{
    private readonly (string Raw, string Ascii, bool NumberStart)[] _words;

    internal SubscriptionNameSearch(string query)
    {
        var terms = query.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)
            .Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        _words = terms.Select(term =>
        {
            var ascii = new string(term.Select(ch => ch is >= '\uFF01' and <= '\uFF5E' ? (char)(ch - 0xFEE0) : ch).ToArray());
            bool digits = true;
            foreach (var rune in ascii.EnumerateRunes()) digits &= Rune.IsDigit(rune);
            return (Raw: term, Ascii: ascii, NumberStart: terms.Length > 1 && digits);
        }).OrderByDescending(word => word.NumberStart).ToArray();
    }

    internal bool IsEmpty => _words.Length == 0;

    internal bool Matches(string name) => _words.All(word => Find(name, word.Raw, word.NumberStart) ||
        (!string.Equals(word.Raw, word.Ascii, StringComparison.Ordinal) && Find(name, word.Ascii, word.NumberStart)));

    private static bool Find(string name, string term, bool numberStart)
    {
        var start = 0;
        while (start <= name.Length)
        {
            var found = name.IndexOf(term, start, StringComparison.OrdinalIgnoreCase);
            if (found < 0) return false;
            if (!numberStart || found == 0 ||
                Rune.DecodeLastFromUtf16(name.AsSpan(0, found), out var previous, out _) != OperationStatus.Done ||
                !Rune.IsDigit(previous)) return true;
            start = found + 1;
        }
        return false;
    }
}