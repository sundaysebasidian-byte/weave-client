namespace Weave.Windows.Core.Tests;

public sealed class ExecutableRouteDraftTests
{
    private static WindowsAppRoute Rule(string name) => new()
        { ProcessName = name, DisplayName = name, Target = RouteTarget.Direct() };

    [Theory]
    [InlineData(@"C:\Program Files\Notepad++\notepad++.exe", "notepad++.exe")]
    [InlineData(@"D:\工具\我的 工具.EXE", "我的 工具.EXE")]
    [InlineData("C:/apps/Tool.exe", "Tool.exe")]
    [InlineData(@"\\server\share\portable.exe", "portable.exe")]
    [InlineData(@"\\?\C:\Apps\selected (x64).exe", "selected (x64).exe")]
    public void ExtractsOnlyBasenameWithoutReadingPath(string path, string expected)
    {
        Assert.Equal(expected, ExecutableRouteDraft.NameFromSelectedPath(path));
        Assert.Equal(new[] { $"PROCESS-NAME,{expected},DIRECT" },
            ProcessRuleCompiler.Compile(new[] { Rule(expected) }, new Dictionary<string, SubscriptionRecord>()));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("just-a-name.exe")]
    [InlineData(@"C:relative.exe")]
    [InlineData(@"C:\Apps\")]
    [InlineData(@"C:\Apps\not-an-executable.dll")]
    [InlineData(@"C:\Apps\bad,name.exe")]
    [InlineData(@"C:\Apps\.exe")]
    [InlineData(@"C:\Apps\   .exe")]
    [InlineData(@"C:\Apps\ leading.exe")]
    [InlineData("C:\\Apps\\hidden\u202E.exe")]
    [InlineData("C:\\Apps\\newline\n.exe")]
    public void InvalidOrAmbiguousProcessNameIsNotOffered(string? path) =>
        Assert.Null(ExecutableRouteDraft.NameFromSelectedPath(path));

    [Fact]
    public void OverlongFilenameIsRejected()
        => Assert.Null(ExecutableRouteDraft.NameFromSelectedPath("C:\\Apps\\" + new string('a', 252) + ".exe"));

    [Fact]
    public void SavedRuleCollisionsAreCaseInsensitiveAndLeaveDraftChoiceToCaller()
    {
        var rules = new[] { Rule("Existing.exe") };
        Assert.Equal(ObservedRouteDraftState.AlreadySaved, ExecutableRouteDraft.Assess("EXISTING.EXE", "typed.exe", rules));
        Assert.Equal(ObservedRouteDraftState.ConfirmReplacement, ExecutableRouteDraft.Assess("new++.exe", "typed.exe", rules));
        Assert.Equal(ObservedRouteDraftState.Ready, ExecutableRouteDraft.Assess("new++.exe", " NEW++.EXE ", rules));
        Assert.Equal(ObservedRouteDraftState.Ready, ExecutableRouteDraft.Assess("我的 工具.EXE", "", rules));
        Assert.Equal(ObservedRouteDraftState.Unavailable, ExecutableRouteDraft.Assess("C:\\Apps\\new.exe", "", rules));
        Assert.Equal("Existing.exe", rules[0].ProcessName);
    }

    [Fact]
    public void ExplicitFilenameChoiceDoesNotWidenUntrustedObservedAppNamePolicy()
    {
        Assert.Equal(ObservedRouteDraftState.Ready, ExecutableRouteDraft.Assess("notepad++.exe", "", []));
        Assert.Equal(ObservedRouteDraftState.Unavailable, ObservedRouteDraft.Assess("notepad++.exe", "", []));
    }
}
