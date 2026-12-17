using System.Globalization;
using Weave.Windows.Core;
using Xunit;

namespace Weave.Windows.Core.Tests;

public class SettingsQuickFindTests
{
    [Theory]
    [InlineData("深色", "zh-CN", SettingsQuickFindDestination.Appearance, "外观")]
    [InlineData("dark mode", "zh-CN", SettingsQuickFindDestination.Appearance, "外观")]
    [InlineData("ＤＡＲＫ　ｍｏｄｅ", "en", SettingsQuickFindDestination.Appearance, "Appearance")]
    [InlineData("   Ｔｈｅｍｅ\t dark  ", "en", SettingsQuickFindDestination.Appearance, "Appearance")]
    [InlineData("关闭　托盘", "en", SettingsQuickFindDestination.CloseBehavior, "When closing the window")]
    [InlineData("ＭＩＮＩＭＩＺＥ　ＴＲＡＹ", "en", SettingsQuickFindDestination.CloseBehavior, "When closing the window")]
    [InlineData("  close  button  ", "zh-CN", SettingsQuickFindDestination.CloseBehavior, "点击关闭按钮时")]
    [InlineData("界面语言\u00a0english", "zh-CN", SettingsQuickFindDestination.Language, "语言")]
    [InlineData("language", "en", SettingsQuickFindDestination.Language, "Language")]
    [InlineData("本", "zh-CN", null, null)]
    [InlineData("dark language", "en", null, null)]
    [InlineData("DNS", "en", SettingsQuickFindDestination.Dns, "DNS")]
    [InlineData("　ＤＮＳ　", "zh-CN", SettingsQuickFindDestination.Dns, "DNS")]
    [InlineData("加密 DNS", "zh-CN", SettingsQuickFindDestination.Dns, "DNS")]
    [InlineData("自定义 DNS", "en", SettingsQuickFindDestination.Dns, "DNS")]
    [InlineData("DoH", "en", SettingsQuickFindDestination.Dns, "DNS")]
    [InlineData("update", "en", SettingsQuickFindDestination.AppUpdates, "Automatic update checks")]
    [InlineData("ＦＩＮＤ　ＵＰＤＡＴＥＳ", "en", SettingsQuickFindDestination.AppUpdates, "Automatic update checks")]
    [InlineData("检查更新", "zh-CN", SettingsQuickFindDestination.AppUpdates, "自动检查更新")]
    [InlineData("应用更新", "en", SettingsQuickFindDestination.AppUpdates, "Automatic update checks")]
    [InlineData("DNS update", "en", null, null)]
    [InlineData("DoT", "en", null, null)]
    [InlineData("DNS 解析出口实测", "zh-CN", null, null)]
    [InlineData("Windows Update", "en", null, null)]
    [InlineData("proxy", "en", null, null)]
    [InlineData("　\t\n", "zh-CN", null, null)]
    [InlineData(null, "en", null, null)]
    public void MatchesFixedLocalizedRows(string? query, string language,
        SettingsQuickFindDestination? destination, string? label)
    {
        var results = SettingsQuickFindIndex.Search(query, language);
        if (destination is null) { Assert.Empty(results); return; }
        var match = Assert.Single(results);
        Assert.Equal(destination.Value, match.Destination);
        Assert.Equal(label, match.Label);
    }

    [Fact]
    public void SubmittingRequiresCurrentExplicitMatchOrExactlyOneResult()
    {
        var matches = SettingsQuickFindIndex.Search("e", "en");
        Assert.Equal(5, matches.Length);
        Assert.Null(SettingsQuickFindIndex.Resolve("e", "en", null));
        Assert.Equal(SettingsQuickFindDestination.Language, SettingsQuickFindIndex.Resolve("e", "en", matches[2]));
        Assert.Null(SettingsQuickFindIndex.Resolve("e", "zh-CN", matches[2])); // Old-language popup.
        Assert.Null(SettingsQuickFindIndex.Resolve("theme", "en", matches[2])); // Old query.
        Assert.Equal(SettingsQuickFindDestination.Appearance, SettingsQuickFindIndex.Resolve("Ｔｈｅｍｅ", "en", null));
        Assert.Null(SettingsQuickFindIndex.Resolve(" ", "en", matches[2]));
    }

    [Fact]
    public void DnsAndUpdatesResolveLocallyWithoutCultureDependentCaseOrOldChoices()
    {
        var previous = CultureInfo.CurrentCulture;
        try
        {
            CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo("tr-TR");
            Assert.Equal(SettingsQuickFindDestination.Dns,
                SettingsQuickFindIndex.Resolve("CUSTOM DNS", "en", null));
            Assert.Equal(SettingsQuickFindDestination.AppUpdates,
                SettingsQuickFindIndex.Resolve("FIND UPDATES", "en", null));
            var update = Assert.Single(SettingsQuickFindIndex.Search("检查更新", "zh-CN"));
            Assert.Equal(SettingsQuickFindDestination.AppUpdates,
                SettingsQuickFindIndex.Resolve("检查更新", "zh-CN", update));
            Assert.Null(SettingsQuickFindIndex.Resolve("DNS", "zh-CN", update));
            Assert.Null(SettingsQuickFindIndex.Resolve("check for updates", "en", update));
            Assert.Null(SettingsQuickFindIndex.Resolve("e", "en", null));
        }
        finally { CultureInfo.CurrentCulture = previous; }
    }

    [Fact]
    public void OversizedInputDoesNotBecomeATruncatedActionableQuery()
    {
        var next = "theme" + new string(' ', SettingsQuickFindIndex.MaxQueryLength);
        Assert.Empty(SettingsQuickFindIndex.Search(next, "en"));
        Assert.Null(SettingsQuickFindIndex.Resolve(next, "en", null));
    }
}
