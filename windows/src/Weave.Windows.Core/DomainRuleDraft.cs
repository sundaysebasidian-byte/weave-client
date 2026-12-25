namespace Weave.Windows.Core;

// Connections and unrelated preference saves consume only an explicitly saved draft.
internal sealed class DomainRuleDraft
{
    internal string Committed { get; private set; } = "";
    internal void Restore(string? text) => Committed = text ?? "";
    internal bool Differs(string? draft) => !string.Equals(LineEndings(draft), LineEndings(Committed), StringComparison.Ordinal);
    private static string LineEndings(string? text) => (text ?? "").Replace("\r\n","\n",StringComparison.Ordinal).Replace('\r','\n');

    internal int? ValidateAndSave(string text, Func<string, bool> persist)
    {
        var rules = DomainRoute.Parse(text);
        if (!persist(text)) return null;
        Committed = text;
        return rules.Count;
    }
}
