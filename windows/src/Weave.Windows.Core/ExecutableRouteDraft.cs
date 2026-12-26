using System.Globalization;

namespace Weave.Windows.Core;

// A user-selected executable is a source of a process basename only. No file
// contents, installed-app scan, path persistence, launch, or routing action.
internal static class ExecutableRouteDraft
{
    internal static string? NameFromSelectedPath(string? selectedPath)
    {
        if (string.IsNullOrEmpty(selectedPath)) return null;
        // The desktop picker returns a full Windows path. Match both separators
        // lexically so the validator and tests do not depend on the host filesystem.
        int separator = Math.Max(selectedPath.LastIndexOf('\\'), selectedPath.LastIndexOf('/'));
        if (separator < 0 || separator == selectedPath.Length - 1) return null;
        var name = selectedPath[(separator + 1)..];
        // The real writer trims the name. Never silently select a different name.
        // Also refuse format controls which may disguise the displayed filename.
        if (name.Length <= 4 || name != name.Trim() ||
            string.IsNullOrWhiteSpace(name[..^4]) ||
            name.Any(c => char.GetUnicodeCategory(c) == UnicodeCategory.Format) ||
            !ProcessRuleCompiler.IsValidProcessName(name))
            return null;
        return name;
    }

    internal static ObservedRouteDraftState Assess(string? name, string currentDraft, IEnumerable<WindowsAppRoute> routes)
    {
        if (string.IsNullOrEmpty(name) || !ProcessRuleCompiler.IsValidProcessName(name) ||
            name != name.Trim() || string.IsNullOrWhiteSpace(name[..^4]) ||
            name.Any(c => char.GetUnicodeCategory(c) == UnicodeCategory.Format))
            return ObservedRouteDraftState.Unavailable;
        return ObservedRouteDraft.AssessValidatedName(name, currentDraft, routes);
    }
}
