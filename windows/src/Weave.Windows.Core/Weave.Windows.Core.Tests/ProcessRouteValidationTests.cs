namespace Weave.Windows.Core.Tests;

public sealed class ProcessRouteValidationTests
{
    private static readonly IReadOnlyDictionary<string, SubscriptionRecord> Empty = new Dictionary<string, SubscriptionRecord>();
    private static WindowsAppRoute Rule(string process, RouteTarget? target = null) => new()
        {ProcessName=process,DisplayName=process,Target=target ?? RouteTarget.Direct()};

    [Theory]
    [InlineData("tool")]
    [InlineData("bad,app.exe")]
    [InlineData("bad\napp.exe")]
    [InlineData("C:\\apps\\tool.exe")]
    [InlineData("a/b.exe")]
    [InlineData("*.exe")]
    [InlineData(".exe")]
    public void WontProduceNeverMatchingWindowsAppRules(string process) =>
        Assert.Throws<InvalidDataException>(() => ProcessRuleCompiler.Compile([Rule(process)], Empty));

    [Fact]
    public void EquivalentDuplicateIsRemovedButConflictingTargetRequiresCorrection()
    {
        Assert.Equal(["PROCESS-NAME,Tool.exe,DIRECT"],
            ProcessRuleCompiler.Compile([Rule("Tool.exe"),Rule(" tool.EXE ")], Empty));
        Assert.Throws<InvalidDataException>(() =>
            ProcessRuleCompiler.Compile([Rule("Tool.exe"),Rule(" tool.EXE ", RouteTarget.Block())], Empty));
    }

    [Fact]
    public void SupportedUnicodeAndSpacesArePreserved()
    {
        Assert.Equal(["PROCESS-NAME,我的工具 A.exe,DIRECT"], ProcessRuleCompiler.Compile([Rule(" 我的工具 A.exe ")], Empty));
    }
    [Fact]
    public void RejectedRouteLeavesNoCredentialBearingRuntimeArtifacts()
    {
        using var importer = new SubscriptionImporter();
        var profile = importer.ImportText("fixture", "inline://fixture",
            "proxies: [{name: fixture, type: http, server: 127.0.0.1, port: 333, password: synthetic}]");
        var dir = Path.Combine(Path.GetTempPath(), "weave-route-" + Guid.NewGuid().ToString("N"));
        try
        {
            Assert.Throws<InvalidDataException>(() => new MihomoConfigBuilder().Build([profile], [Rule("stale.exe", RouteTarget.Fixed(profile.Id,"missing"))],
                profile.Id, null, new() { EnableTun = false }, dir));
            Assert.False(Directory.Exists(dir));
        }
        finally { if (Directory.Exists(dir)) Directory.Delete(dir, true); }
    }
}
