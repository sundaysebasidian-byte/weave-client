using System.Globalization;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>What the user wants from one subscription. Set only by hand: nothing a provider sends can change it.</summary>
public sealed partial record SubscriptionOptions
{
    private const int MaxWords = 24, MaxWordLength = 48;

    /// <summary>Empty for Weave's own.</summary>
    public string UserAgent { get; init; } = "";
    /// <summary>Nodes with one of these words in the name are left out. Separated by commas.</summary>
    public string HiddenWords { get; init; } = "";
    /// <summary>Nodes that say they cost more than this are left out.</summary>
    public double? MaxMultiplier { get; init; }
    /// <summary>Hours between automatic checks, or null to follow the general setting.</summary>
    public int? CheckHours { get; init; }

    [JsonIgnore]
    internal bool Filters => HiddenWords.Length > 0 || MaxMultiplier is not null;

    internal static bool ValidUserAgent(string value) => value.Length <= 256 && value == value.Trim() && value.All(character => character is >= ' ' and <= '~');

    /// <summary>Null when the text is not usable as a list of words.</summary>
    internal static string? NormalizeWords(string text)
    {
        var words = text.Split([',', '，', '\n', '\r'], StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries)
            .Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
        return words.Length <= MaxWords && words.All(word => word.Length <= MaxWordLength && !word.Any(char.IsControl)) ? string.Join(", ", words) : null;
    }

    internal bool Hides(string name) =>
        HiddenWords.Split(',', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries).Any(word => name.Contains(word, StringComparison.OrdinalIgnoreCase)) ||
        MaxMultiplier is { } limit && Multiplier(name) is { } cost && cost > limit;

    // A letter or a decimal fragment beside the number is usually a model, version or resolution.
    [GeneratedRegex(@"(?<![A-Za-z0-9.])(?:([0-9]{1,5}(?:\.[0-9]{1,4})?)\s*[xX×倍]|[xX×]\s*([0-9]{1,5}(?:\.[0-9]{1,4})?))(?![A-Za-z0-9.])")]
    private static partial Regex MultiplierPattern();

    /// <summary>Null when the name states no factor, or several different ones.</summary>
    internal static double? Multiplier(string name)
    {
        double? found = null;
        foreach (Match match in MultiplierPattern().Matches(name))
        {
            var value = double.Parse(match.Groups[1].Success ? match.Groups[1].Value : match.Groups[2].Value, CultureInfo.InvariantCulture);
            if (value <= 0 || found is not null && found != value) return null;
            found = value;
        }
        return found;
    }
}
