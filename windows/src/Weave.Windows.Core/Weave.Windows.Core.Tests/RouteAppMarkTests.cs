using System.Text.Json;
namespace Weave.Windows.Core.Tests;

public class RouteAppMarkTests
{
    [Theory]
    [InlineData("browser.exe", "BR")]
    [InlineData("Quick Notes.exe", "QN")]
    [InlineData("alpha-beta.exe", "AB")]
    [InlineData("终端.exe", "终端")]
    [InlineData("7.exe", "7")]
    [InlineData("𐐨-tool.EXE", "𐐀T")]
    [InlineData("e\u0301cho.exe", "ÉC")]
    [InlineData("🛸.exe", "▦")]
    [InlineData(" .exe", "▦")]
    [InlineData(null, "▦")]
    public void BoundedNamesRespectSuffixWordsAndUnicode(string? input, string expected)
        => Assert.Equal(expected, RouteAppMark.From(input));

    [Fact] public void InvalidLegacyUtf16FallsBackSafely()
        => Assert.Equal("▦", RouteAppMark.From("\ud800.exe"));

    [Fact] public void DecorativeAndAccessibleLabelsAreNotPersisted()
    {
        var rule = new WindowsAppRoute { ProcessName="Quick Notes.exe", DisplayName="Quick Notes", Target=RouteTarget.Direct() };
        Assert.Equal("QN", rule.AppMark);
        Assert.Contains("Quick Notes.exe",rule.DeleteLabel);
        using var json = JsonDocument.Parse(JsonSerializer.Serialize(rule));
        Assert.Equal(new[]{"DisplayName","ProcessName","Target"},json.RootElement.EnumerateObject().Select(p=>p.Name).Order().ToArray());
        var notified = new List<string?>();
        rule.PropertyChanged += (_, e) => notified.Add(e.PropertyName);
        rule.RefreshLanguage();
        Assert.Contains(nameof(rule.DeleteLabel),notified);
    }
}
