namespace Weave.Windows.Core;

// Connections and unrelated preference saves consume only an explicitly saved draft.
// A restore confirmation covers only these exact editor and committed texts.
internal sealed record DomainRuleRestore(string Draft, string Committed);

internal sealed class DomainRuleDraft
{
    internal string Committed { get; private set; } = "";
    internal void Restore(string? text) => Committed = text ?? "";
    internal bool Differs(string? draft) => !string.Equals(LineEndings(draft), LineEndings(Committed), StringComparison.Ordinal);
    private static string LineEndings(string? text) => (text ?? "").Replace("\r\n","\n",StringComparison.Ordinal).Replace('\r','\n');

    internal DomainRuleRestore? CaptureRestore(string draft) => Differs(draft) ? new(draft, Committed) : null;

    internal string? ResolveRestore(DomainRuleRestore capture, string currentDraft) =>
        string.Equals(capture.Draft, currentDraft, StringComparison.Ordinal) &&
        string.Equals(capture.Committed, Committed, StringComparison.Ordinal) &&
        Differs(currentDraft) ? Committed : null;

    // A local save need not request a reconnect for a no-op text save or when
    // neither selected nor running mode consumes custom domain/IP rules.
    internal static bool NeedsReconnect(bool changed, RoutingMode selected, RoutingMode applied) =>
        changed && (selected == RoutingMode.Rule || applied == RoutingMode.Rule);

    internal int? ValidateAndSave(string text, Func<string, bool> persist)
    {
        var rules = DomainRoute.Parse(text);
        if (!persist(text)) return null;
        Committed = text;
        return rules.Count;
    }
}
