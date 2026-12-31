namespace Weave.Windows.Core.Tests;

public sealed class EncryptedBackupTests
{
    private const string Passphrase = "密码口令12345";
    private static readonly SubscriptionImporter Importer = new();
    private static readonly BackupContent Nothing = new([], "", "", [], []);

    // Written with the same Java classes and data layout as the Android app.
    private const string Android =
        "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";

    [Fact]
    public void AnAndroidBackupAddsWhatWindowsCanUse()
    {
        var added = BackupDocument.ReadAdditions(BackupFile.Decrypt(Convert.FromBase64String(Android), Passphrase), Nothing, Importer, default);
        var record = Assert.Single(added.Subscriptions);
        Assert.Equal(("机场", "https://sub.example.com/x", 168), (record.Name, record.Source, record.Options!.CheckHours));
        Assert.Equal(["香港 01", "日本 02"], record.Nodes.Select(node => node.RawName));
        Assert.Equal("DOMAIN-SUFFIX,example.org,PROXY\nIP-CIDR,192.0.2.0/24,REJECT", added.Rules);
        Assert.Collection(added.Services,
            ai => Assert.Equal(("ai", record.Nodes[1].Id), (ai.Id, ai.Target.NodeId)),
            own => Assert.Equal(("c-222222223333", "公司", "corp.example\n10.0.0.0/8", RouteKind.Direct), (own.Id, own.Name, own.Entries, own.Target.Kind)));
        // The rule that is off, the exit through a group and the Android program.
        Assert.Equal(3, added.Skipped);
    }

    [Fact]
    public void EverythingComesBackOnAnotherComputerAndNothingTwice()
    {
        var record = Importer.ImportText("机场", "https://sub.example.com/x", """
            proxies:
              - {name: A, type: trojan, server: a.example.com, port: 443, password: p}
              - {name: B, type: trojan, server: b.example.com, port: 443, password: p}
            """, new() { MaxMultiplier = 2, CheckHours = 12, UserAgent = "clash-verge/2" });
        var content = new BackupContent([record], "# mine\nDOMAIN-SUFFIX,example.org,DIRECT\nDST-PORT,22,DIRECT", "nas.example = 192.168.1.2",
            [new("ai", "", "", RouteTarget.Fixed(record.Id, record.Nodes[1].Id)), new("c-0123456789ab", "公司", "corp.example", RouteTarget.Direct()),
             new("c-ba9876543210", "广告", "+.ads.example\nDOMAIN-KEYWORD,track", RouteTarget.Block(), "https://lists.example/ads.txt", DateTimeOffset.UnixEpoch),
             new("games", "", "", RouteTarget.Automatic(RouteTarget.AllSubscriptions, "HK"))],
            [new() { ProcessName = "a.exe", DisplayName = "A", Target = RouteTarget.Automatic(record.Id) }]);
        var entries = BackupFile.Decrypt(BackupFile.Encrypt(BackupDocument.Write(content, RoutingMode.Rule, DateTimeOffset.UtcNow, "1"), Passphrase), Passphrase);

        var added = BackupDocument.ReadAdditions(entries, Nothing, Importer, default);
        Assert.Equal(record.Options, added.Subscriptions.Single().Options);
        Assert.Equal((2, 1, 0), (added.RuleCount, added.NameCount, added.Skipped));
        Assert.Equal(record.Nodes[1].Id, added.Services[0].Target.NodeId);
        Assert.Equal((content.Services[2].Entries, content.Services[2].Source, content.Services[2].Updated), (added.Services[2].Entries, added.Services[2].Source, added.Services[2].Updated));
        Assert.Equal((RouteTarget.AllSubscriptions, "HK"), (added.Services[3].Target.SubscriptionId, added.Services[3].Target.Words));
        Assert.DoesNotContain("ads.example", entries["settings.json"]);
        Assert.Equal(record.Id, added.Apps.Single().Target.SubscriptionId);

        Assert.True(BackupDocument.ReadAdditions(entries, content, Importer, default).IsEmpty);
    }

    [Fact]
    public void AnExitFollowsTheSubscriptionThatIsAlreadyThere()
    {
        const string yaml = "proxies:\n  - {name: A, type: trojan, server: a.example.com, port: 443, password: p}\n";
        var there = Importer.ImportText("Mine", "https://sub.example.com/x", yaml.Replace("password: p", "password: newer"));
        var backup = Importer.ImportText("Theirs", "https://sub.example.com/x", yaml);
        var entries = BackupDocument.Write(Nothing with { Subscriptions = [backup], Services = [new("ai", "", "", RouteTarget.Fixed(backup.Id, backup.Nodes[0].Id))] }, RoutingMode.Rule, DateTimeOffset.UtcNow, "1");
        var added = BackupDocument.ReadAdditions(entries, Nothing with { Subscriptions = [there] }, Importer, default);
        Assert.Empty(added.Subscriptions);
        Assert.Equal((there.Id, there.Nodes[0].Id), (added.Services.Single().Target.SubscriptionId, added.Services.Single().Target.NodeId));
    }

    [Fact]
    public void RowsThatAndroidRefusesStayInTheWindowsPart()
    {
        var entries = BackupDocument.Write(Nothing with { Rules = "DOMAIN,nas,DIRECT\nDOMAIN,a.example,PROXY\nDST-PORT,22,DIRECT" }, RoutingMode.Rule, DateTimeOffset.UtcNow, "1");
        using var rules = System.Text.Json.JsonDocument.Parse(entries["local-rules.json"]);
        Assert.Equal("a.example", rules.RootElement.EnumerateArray().Single().GetProperty("value").GetString());
        Assert.Equal(3, BackupDocument.ReadAdditions(entries, Nothing, Importer, default).RuleCount);
    }

    [Fact]
    public void AWrongPassphraseOrAChangedFileIsRefused()
    {
        var file = BackupFile.Encrypt(BackupDocument.Write(Nothing, RoutingMode.Rule, DateTimeOffset.UtcNow, "1"), Passphrase);
        Assert.Throws<InvalidDataException>(() => BackupFile.Decrypt(file, "something else"));
        foreach (var index in new[] { 0, 4, 6, 10, 30, 50, file.Length - 1 })
        {
            var changed = (byte[])file.Clone();
            changed[index] ^= 0x10;
            Assert.Throws<InvalidDataException>(() => BackupFile.Decrypt(changed, Passphrase));
        }
        Assert.Throws<InvalidDataException>(() => BackupFile.Decrypt(file.AsSpan(0, 40), Passphrase));
        Assert.Throws<InvalidDataException>(() => BackupFile.Encrypt(new Dictionary<string, string> { ["a.json"] = "" }, "short"));
    }

    [Theory]
    [InlineData("manifest.json", "[]")]
    [InlineData("manifest.json", "{\"format\":\"weave-backup\",\"version\":9}")]
    [InlineData("subscriptions.json", "[{}]")]
    [InlineData("subscriptions.json", "nope")]
    [InlineData("local-rules.json", "[{\"type\":3}]")]
    public void AMalformedBackupIsRefusedWhole(string name, string text)
    {
        var entries = new Dictionary<string, string> { ["manifest.json"] = "{\"format\":\"weave-backup\",\"version\":2}", [name] = text };
        Assert.Throws<InvalidDataException>(() => BackupDocument.ReadAdditions(entries, Nothing, Importer, default));
    }

    [Fact]
    public void WritesASampleForOtherReaders()
    {
        if (Environment.GetEnvironmentVariable("WEAVE_BACKUP_SAMPLE") is { Length: > 0 } path)
            File.WriteAllBytes(path, BackupFile.Encrypt(BackupDocument.Write(Nothing with { Rules = "DOMAIN,a.example,PROXY" }, RoutingMode.Rule, DateTimeOffset.UtcNow, "1"), Passphrase));
    }
}
