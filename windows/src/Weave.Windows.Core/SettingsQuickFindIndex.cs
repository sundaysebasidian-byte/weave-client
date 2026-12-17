namespace Weave.Windows.Core;

public enum SettingsQuickFindDestination
{
    Appearance,
    CloseBehavior,
    Language,
    Dns,
    AppUpdates,
}

public sealed record SettingsQuickFindResult(SettingsQuickFindDestination Destination, string Label);

/// <summary>Fixed local index of ordinary Settings rows. Results are destinations, never actions.</summary>
public static class SettingsQuickFindIndex
{
    public const int MaxQueryLength = 128;

    private static readonly (SettingsQuickFindDestination Destination, string Label, string[] Keywords)[] Rows =
    [
        (SettingsQuickFindDestination.Appearance, "外观",
            ["主题", "配色", "浅色", "深色", "跟随系统", "theme", "palette", "light mode", "dark mode", "system theme", "color", "colour"]),
        (SettingsQuickFindDestination.CloseBehavior, "点击关闭按钮时",
            ["关闭窗口", "关闭行为", "最小化到托盘", "退出程序", "close button", "close behavior", "minimize to tray", "quit", "exit app"]),
        (SettingsQuickFindDestination.Language, "语言",
            ["界面语言", "简体中文", "英语", "英文", "English", "Chinese", "locale", "interface language"]),
        (SettingsQuickFindDestination.Dns, "DNS",
            ["域名解析", "加密 DNS", "广告过滤", "家庭过滤", "自订 DNS", "自定义 DNS", "encrypted DNS", "DNS over HTTPS", "DoH", "ad filtering", "family filtering", "custom DNS", "resolver"]),
        (SettingsQuickFindDestination.AppUpdates, "自动检查更新",
            ["检查更新", "应用更新", "app update", "application updates", "find updates", "check for updates", "version check"]),
    ];

    public static SettingsQuickFindResult[] Search(string? query, string language)
    {
        if (string.IsNullOrWhiteSpace(query) || query.Length > MaxQueryLength)
            return [];

        // Same fullwidth ASCII / whitespace entry rules as Android. Every word must match this row
        // (possibly across its aliases), not an unrelated row. There are no numeric labels here.
        var normalized = string.Create(query.Length, query, static (buffer, value) =>
        {
            for (var i = 0; i < value.Length; i++)
                buffer[i] = value[i] is >= '！' and <= '～' ? (char)(value[i] - 0xfee0) : value[i];
        });
        var words = normalized.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        return Rows.Where(row => words.All(word => Matches(word, row.Label)
                || Matches(word, L.Translate(row.Label, "en"))
                || row.Keywords.Any(keyword => Matches(word, keyword))))
            .Select(row => new SettingsQuickFindResult(row.Destination, L.Translate(row.Label, language)))
            .ToArray();
    }

    // Typing or arrowing never activates a row. A submitted selection must still match the
    // current query and culture; bare Enter only navigates when the answer is unambiguous.
    public static SettingsQuickFindDestination? Resolve(string? query, string language, SettingsQuickFindResult? chosen)
    {
        var results = Search(query, language);
        if (chosen is not null)
            return results.Contains(chosen) ? chosen.Destination : null;
        return results.Length == 1 ? results[0].Destination : null;
    }

    private static bool Matches(string word, string value) => value.Contains(word, StringComparison.OrdinalIgnoreCase);
}
