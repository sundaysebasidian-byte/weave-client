namespace Weave.Windows.Core.Tests;

public class ObservedRouteDraftTests
{
    private static WindowsAppRoute Saved(string name) => new() { ProcessName = name, DisplayName = name, Target = RouteTarget.Direct() };

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("other")]
    [InlineData(@"C:\Private\app.exe")]
    [InlineData("proxy.exe\n")]
    public void UnknownOrUnsafeNameNeverBecomesDraft(string? name)
        => Assert.Equal(ObservedRouteDraftState.Unavailable, ObservedRouteDraft.Assess(name, "", []));

    [Theory]
    [InlineData("", true)]
    [InlineData("  ", true)]
    [InlineData("Browser.exe", true)]
    [InlineData(" BROWSER.EXE ", true)]
    [InlineData("notes.exe", false)]
    public void PreservesExistingDraftUnlessExplicitlyReplaced(string draft, bool ready)
        => Assert.Equal(ready ? ObservedRouteDraftState.Ready : ObservedRouteDraftState.ConfirmReplacement,
            ObservedRouteDraft.Assess("browser.exe", draft, [Saved("notes.exe")]));

    [Fact] public void ExistingSavedRuleWinsEvenIfDraftCouldBeFilled()
        => Assert.Equal(ObservedRouteDraftState.AlreadySaved, ObservedRouteDraft.Assess("Browser.exe", "", [Saved("BROWSER.EXE")]));
}
