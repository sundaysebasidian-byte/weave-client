using System.Globalization;
using System.Security.Cryptography;

namespace Weave.Windows.Core;

/// <summary>Local display/input only; the expected challenge and transfer protocol are unchanged.</summary>
internal static class LanConfirmationInput
{
    internal const int Length = 6;

    internal static (int Digits, bool HasOther) Describe(string? value)
    {
        var text = Trim(value.AsSpan());
        var digits = 0;
        foreach (var ch in text)
            if (Decimal(ch) >= 0) digits++;
        return (digits, digits != text.Length);
    }

    internal static bool Matches(string? value, string expected)
    {
        var text = Trim(value.AsSpan());
        if (text.Length != Length || expected.Length != Length) return false;
        Span<byte> entered = stackalloc byte[Length];
        Span<byte> wanted = stackalloc byte[Length];
        for (var i = 0; i < Length; i++)
        {
            var digit = Decimal(text[i]);
            if (digit < 0 || !char.IsAsciiDigit(expected[i])) return false;
            entered[i] = (byte)('0' + digit);
            wanted[i] = (byte)expected[i];
        }
        // Preserve the six ASCII bytes of the expected challenge, including every leading zero.
        return CryptographicOperations.FixedTimeEquals(entered, wanted);
    }

    private static int Decimal(char value) => char.IsAsciiDigit(value)
        ? value - '0' : CharUnicodeInfo.GetDecimalDigitValue(value);

    private static ReadOnlySpan<char> Trim(ReadOnlySpan<char> value)
    {
        // Android's Kotlin/JVM trim: Character.isWhitespace || Character.isSpaceChar.
        // Only leading/trailing whitespace is ignored; internal characters are never skipped.
        var left = 0;
        var right = value.Length;
        while (left < right && IsOuterSpace(value[left])) left++;
        while (left < right && IsOuterSpace(value[right - 1])) right--;
        return value[left..right];
    }

    private static bool IsOuterSpace(char value) =>
        char.IsSeparator(value) || value is >= '\t' and <= '\r' or >= '\u001c' and <= '\u001f';
}
