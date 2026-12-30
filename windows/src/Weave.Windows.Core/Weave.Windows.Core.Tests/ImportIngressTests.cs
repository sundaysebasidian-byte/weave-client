namespace Weave.Windows.Core.Tests;

public sealed class ImportIngressTests
{
    [Theory]
    [InlineData("a.yaml", "https://example.invalid/a", "SubscriptionFile")]
    [InlineData("a.yml", null, "SubscriptionFile")]
    [InlineData("a.json", null, "SubscriptionFile")]
    [InlineData("a.ZIP", null, "ProviderArchive")]
    [InlineData("a.png", null, "QrImage")]
    [InlineData("a.JPG", null, "QrImage")]
    [InlineData("a.jpeg", null, "QrImage")]
    [InlineData("a.bmp", null, "QrImage")]
    [InlineData("a.webp", null, "QrImage")]
    [InlineData(null, "  weave://lan/v1/fixture  ", "TransferInvitation")]
    [InlineData(null, "WEAVE://lan/v1/fixture", "TransferInvitation")]
    [InlineData(null, " HTTPS://example.invalid/sub ", "RemoteSubscription")]
    [InlineData(null, "proxies:\n  - name: fixture", "SubscriptionText")]
    [InlineData(null, "ss://fixture", "SubscriptionText")]
    [InlineData(null, "http://example.invalid", "SubscriptionText")]
    [InlineData(null, "  ", "None")]
    [InlineData(null, null, "None")]
    public void IntentClassificationNeverTakesASecondaryRepresentation(string? path,string? text,string kind)
        =>Assert.Equal(kind,ImportIngress.Classify(path,text).ToString());

    [Theory]
    [InlineData(0,null)]
    [InlineData(2,"a.yaml")]
    [InlineData(100,"a.yaml")]
    [InlineData(1,null)]
    [InlineData(1,"")]
    [InlineData(1,"  ")]
    public void AmbiguousOrUnavailableStorageNeverReturnsAPath(int count,string? path)
        =>Assert.Throws<InvalidDataException>(()=>ImportIngress.SingleStoragePath(count,path));

    [Fact] public void SingleFilePathIsReturnedExactlyNotNormalized()
        =>Assert.Equal("folder name/one.yaml",ImportIngress.SingleStoragePath(1,"folder name/one.yaml"));

    [Theory]
    [InlineData("https://example.invalid/a\rhttps://example.invalid/b")]
    [InlineData("https://example.invalid/a\nhttps://example.invalid/b")]
    [InlineData("https://example.invalid/a\tsecret")]
    [InlineData("https://example.invalid/a https://example.invalid/b")]
    [InlineData("https://example.invalid/a\u2028https://example.invalid/b")]
    [InlineData("weave://lan/v1/a\u00a0weave://lan/v1/b")]
    [InlineData("weave://lan/v1/a\rweave://lan/v1/b")]
    [InlineData("weave://lan/v1/a\0extra")]
    public void ControlSeparatedLinkInputNeverBecomesSingleRequest(string text)
        =>Assert.Throws<InvalidDataException>(()=>ImportIngress.Classify(null,text));

    [Fact] public void RealUriWouldAcceptSeparatedDataButEncodedSpaceRemainsAValidIntent()
    {
        var combined = "https://example.invalid/a https://other.invalid/second";
        Assert.True(Uri.TryCreate(combined,UriKind.Absolute,out var uri));
        Assert.Equal("example.invalid",uri.Host);
        Assert.Contains("%20",uri.AbsoluteUri);
        Assert.Throws<InvalidDataException>(()=>ImportIngress.Classify(null,combined));
        Assert.Equal(ImportIngressKind.RemoteSubscription,ImportIngress.Classify(null,"https://example.invalid/a%20b"));
    }

    [Fact] public void OversizedTransferCannotBeTruncatedToAnInvitation()
        =>Assert.Throws<InvalidDataException>(()=>ImportIngress.Classify(null,"weave://"+new string('x',2048)));

    [Fact] public void BilingualErrorsAreProductOwnedNotInputValues()
    {
        var text=L.Translate("请一次拖入一份文件；多份订阅可以使用 Weave ZIP 导出包。","en");
        Assert.StartsWith("Drop one file",text);
        Assert.Equal("无法读取剪贴板内容，请重试。",L.Translate("无法读取剪贴板内容，请重试。","zh-CN"));
        Assert.Equal("Could not read the clipboard. Try again.",L.Translate("无法读取剪贴板内容，请重试。","en"));
    }
}
