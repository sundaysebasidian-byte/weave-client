global using Fields = System.Collections.Generic.IReadOnlyDictionary<string, object?>;

using System.Globalization;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core;

// Providers are loose about types: a port may be "443", a flag may be 1 and a list may be one
// string. Every reader goes through these accessors instead of handling that on its own.
internal static class ImportValues
{
    internal static readonly Fields NoFields = new Dictionary<string, object?>();

    internal static object? Get(this Fields fields, string key) => fields.TryGetValue(key, out var value) ? value : null;

    internal static string? Text(this Fields fields, params ReadOnlySpan<string> keys)
    {
        foreach (var key in keys) if (AsText(fields.Get(key)) is { } text) return text;
        return null;
    }

    internal static string? AsText(object? value) => value switch
    {
        string text => string.IsNullOrWhiteSpace(text) ? null : text,
        bool flag => flag ? "true" : "false",
        long number => number.ToString(CultureInfo.InvariantCulture),
        double number => Math.Abs(number) < 1e15 && number == Math.Round(number)
            ? ((long)number).ToString(CultureInfo.InvariantCulture) : number.ToString(CultureInfo.InvariantCulture),
        _ => null,
    };

    internal static int? AsInt(string? text) =>
        int.TryParse(text?.Trim(), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var number) ? number : null;

    internal static int? Int(this Fields fields, params ReadOnlySpan<string> keys) => AsInt(fields.Text(keys));

    internal static bool Flag(this Fields fields, params ReadOnlySpan<string> keys) => fields.Text(keys) is { } text && IsTrue(text);

    internal static bool IsTrue(string text) => text == "1" ||
        text.Equals("true", StringComparison.OrdinalIgnoreCase) || text.Equals("yes", StringComparison.OrdinalIgnoreCase);

    internal static Fields? Object(this Fields fields, string key) => fields.Get(key) as Fields;

    internal static List<Fields> Objects(this Fields fields, string key) =>
        fields.Get(key) is List<object?> list ? list.OfType<Fields>().ToList() : [];

    /// <summary>A list, or one string that separates its members with commas.</summary>
    internal static List<string> Strings(this Fields fields, params ReadOnlySpan<string> keys)
    {
        foreach (var key in keys)
        {
            var values = fields.Get(key) is List<object?> list
                ? list.Select(AsText).OfType<string>() : (AsText(fields.Get(key)) ?? "").Split(',');
            var result = values.Select(value => value.Trim()).Where(value => value.Length > 0).ToList();
            if (result.Count > 0) return result;
        }
        return [];
    }

    /// <summary>HTTP header names have no fixed spelling in configuration files.</summary>
    internal static Dictionary<string, string> Headers(this Fields fields)
    {
        var result = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var (key, value) in fields)
            if ((value is List<object?> list ? list.FirstOrDefault() : value) is string text && !string.IsNullOrWhiteSpace(text))
                result[key.Equals("host", StringComparison.OrdinalIgnoreCase) ? "Host" : key] = text;
        return result;
    }

    /// <summary><c>+</c> means a space only in a query, never in a user name, password or label.</summary>
    internal static string PercentDecode(string value, bool form = false)
    {
        if (!value.Contains('%') && (!form || !value.Contains('+'))) return value;
        var bytes = new List<byte>(value.Length);
        var pending = form ? value.Replace('+', ' ') : value;
        for (var index = 0; index < pending.Length; index++)
        {
            if (pending[index] == '%')
            {
                // A stray percent sign means that the text was never encoded.
                if (index + 2 >= pending.Length || !byte.TryParse(pending.AsSpan(index + 1, 2), NumberStyles.AllowHexSpecifier,
                        CultureInfo.InvariantCulture, out var octet)) return value;
                bytes.Add(octet);
                index += 2;
                continue;
            }
            var length = char.IsHighSurrogate(pending[index]) && index + 1 < pending.Length ? 2 : 1;
            bytes.AddRange(Encoding.UTF8.GetBytes(pending, index, length));
            index += length - 1;
        }
        return Encoding.UTF8.GetString(bytes.ToArray());
    }

    /// <summary>Both alphabets, with or without padding and line breaks. Text that is not valid UTF-8 is never repaired into a credential.</summary>
    internal static string? DecodeBase64(string value)
    {
        var compact = new StringBuilder(value.Length + 3);
        foreach (var character in value) if (!char.IsWhiteSpace(character)) compact.Append(character);
        // Some generators percent-encode the padding of an otherwise ordinary component.
        var text = PercentDecode(compact.ToString()).TrimEnd('=').Replace('-', '+').Replace('_', '/');
        if (text.Length == 0 || text.Length % 4 == 1) return null;
        try { return StrictUtf8.GetString(Convert.FromBase64String(text.PadRight((text.Length + 3) / 4 * 4, '='))); }
        catch (Exception error) when (error is FormatException or DecoderFallbackException) { return null; }
    }

    internal static byte[]? DecodeBytes(string value)
    {
        var text = value.Trim().TrimEnd('=').Replace('-', '+').Replace('_', '/');
        try { return Convert.FromBase64String(text.PadRight((text.Length + 3) / 4 * 4, '=')); }
        catch (FormatException) { return null; }
    }

    private static readonly UTF8Encoding StrictUtf8 = new(false, true);

    /// <summary>Drops what neither YAML nor a protocol field can carry, such as control characters.</summary>
    internal static string Readable(string value)
    {
        if (value.All(character => character is >= ' ' and <= '~')) return value;
        var text = new StringBuilder(value.Length);
        foreach (var rune in value.EnumerateRunes())
            if (!Rune.IsControl(rune) && rune.Value is not (0x2028 or 0x2029 or 0xFEFF or 0xFFFD or 0xFFFE or 0xFFFF)) text.Append(rune.ToString());
        return text.ToString();
    }

    internal static object? ParseJson(string text)
    {
        try
        {
            using var document = JsonDocument.Parse(text, new JsonDocumentOptions
                { CommentHandling = JsonCommentHandling.Skip, AllowTrailingCommas = true, MaxDepth = 40 });
            return FromJson(document.RootElement);
        }
        catch (JsonException) { return null; }
    }

    private static object? FromJson(JsonElement element)
    {
        switch (element.ValueKind)
        {
            case JsonValueKind.String: return element.GetString();
            case JsonValueKind.True: return true;
            case JsonValueKind.False: return false;
            case JsonValueKind.Number: return element.TryGetInt64(out var number) ? number : element.GetDouble();
            case JsonValueKind.Array: return element.EnumerateArray().Select(FromJson).ToList();
            case JsonValueKind.Object:
                var fields = new Dictionary<string, object?>(StringComparer.Ordinal);
                foreach (var property in element.EnumerateObject()) fields[property.Name] = FromJson(property.Value);
                return fields;
            default: return null;
        }
    }

    internal static string Before(this string value, char separator, string? missing = null)
    {
        var at = value.IndexOf(separator);
        return at < 0 ? missing ?? value : value[..at];
    }

    internal static string After(this string value, char separator, string missing = "")
    {
        var at = value.IndexOf(separator);
        return at < 0 ? missing : value[(at + 1)..];
    }

    internal static string? NullIfBlank(this string? value) => string.IsNullOrWhiteSpace(value) ? null : value;
}
