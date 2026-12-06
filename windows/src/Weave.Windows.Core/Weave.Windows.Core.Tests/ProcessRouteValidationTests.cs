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
    [Theory]
    [InlineData(@"./app.exe", null)]
    [InlineData(@"C:my.exe", null)]
    [InlineData(@"C:\App\..\app.exe", null)]
    [InlineData(@"C:\Apps\*.exe", null)]
    [InlineData(@"\\remote\app.exe", null)]
    [InlineData(@"C:\Apps\.exe", null)]
    [InlineData(@"C:\Apps\portable.exe", @"C:\Apps\portable.exe")]
    [InlineData(@"C:/Program Files/便携版/app.EXE", @"C:\Program Files\便携版\app.EXE")]
    public void ProcessPathIsAnExactLocalWindowsPath(string path, string? expected)
    {
        var rule = $"process-path,{path},proxy";
        if (expected is null) { Assert.Throws<InvalidDataException>(() => DomainRoute.Parse(rule)); return; }
        var rules = DomainRoute.Parse(rule);
        var profile = BrokerProfile.FromLocal([], [], null, null, new() { EnableTun=true, DomainRules=rules });
        Assert.Equal($"PROCESS-PATH,{expected},DEFAULT", Assert.Single(DomainRoute.Parse(profile.Settings.DomainRules)).Compile());
    }

    [Fact]
    public async Task NativeConfigurationUsesSpecificExecutableBeforeNameButKeepsExistingDefault()
    {
        using var importer = new SubscriptionImporter();
        var profile = importer.ImportText("fixture", "inline://fixture",
            "proxies: [{name: fixture, type: http, server: 127.0.0.1, port: 333}]");
        var dir = Path.Combine(Path.GetTempPath(), "weave-name-order-" + Guid.NewGuid().ToString("N"));
        try
        {
            var bundle = new MihomoConfigBuilder().Build([profile], [Rule("browser.exe", RouteTarget.Direct())],
                profile.Id, null, new() { EnableTun = false, DomainRules = DomainRoute.Parse(
                  "DOMAIN-SUFFIX,example.com,DIRECT\nPROCESS-PATH,C:/App Test/browser.exe,REJECT") }, dir);
            var file = File.ReadAllText(bundle.ConfigPath);
            var exact = file.IndexOf(@"PROCESS-PATH,C:\App Test\browser.exe,REJECT", StringComparison.Ordinal);
            var generic = file.IndexOf("PROCESS-NAME,browser.exe,DIRECT",StringComparison.Ordinal);
            var domain = file.IndexOf("DOMAIN-SUFFIX,example.com,DIRECT",StringComparison.Ordinal);
            Assert.True(exact >= 0 && generic > exact && domain > generic, "exact path, name rule, then domain fallback");
            if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is { Length: > 0 } executable)
            {
                using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(8));
                await using var core = new MihomoProcess(executable);
                Assert.True((await core.ValidateConfigAsync(bundle, deadline.Token)).IsValid);
            }
        }
        finally { await NativeSessionCleanup.DeleteAsync(dir); }
    }
}
