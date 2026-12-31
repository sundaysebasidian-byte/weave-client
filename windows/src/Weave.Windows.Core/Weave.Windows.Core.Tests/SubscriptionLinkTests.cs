namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionLinkTests
{
    [Theory]
    [InlineData("https://sub.example/a?token=1#My%20Plan", "https://sub.example/a?token=1", "My Plan")]
    [InlineData("clash://install-config?url=https%3A%2F%2Fsub.example%2Fa%3Ftoken%3D1%26flag%3Dclash&name=My+Plan", "https://sub.example/a?token=1&flag=clash", "My Plan")]
    [InlineData("clash://install-config?url=https://sub.example/a?token=1&flag=clash", "https://sub.example/a?token=1&flag=clash", null)]
    [InlineData("clash-verge://install-config?url=https://sub.example/a?token=1&name=Plan", "https://sub.example/a?token=1", "Plan")]
    [InlineData("sing-box://import-remote-profile?url=https%3A%2F%2Fsub.example%2Fa#Plan", "https://sub.example/a", "Plan")]
    [InlineData("hiddify://import/https://sub.example/a?url=kept&name=kept#Plan", "https://sub.example/a?url=kept&name=kept", "Plan")]
    [InlineData("hiddify://import/https%3A%2F%2Fsub.example%2Fa", "https://sub.example/a", null)]
    [InlineData("sub://aHR0cHM6Ly9zdWIuZXhhbXBsZS9h#Plan", "https://sub.example/a", "Plan")]
    [InlineData("shadowrocket://add/sub://aHR0cHM6Ly9zdWIuZXhhbXBsZS9h?remark=Plan", "https://sub.example/a", "Plan")]
    [InlineData("weave://import?url=https%3A%2F%2Fsub.example%2Fa", "https://sub.example/a", null)]
    public void OneClickLinksCarryTheirAddress(string text, string address, string? name)
    {
        Assert.Equal(new SubscriptionLink(address, name), SubscriptionLink.Read(text));
        Assert.Equal(ImportIngressKind.RemoteSubscription, ImportIngress.Classify(null, text));
    }

    [Theory]
    [InlineData("weave://lan/v1/fixture?url=https%3A%2F%2Fsub.example%2Fa")]
    [InlineData("clash://install-config?url=http%3A%2F%2Fsub.example%2Fa")]
    [InlineData("clash://install-config?url=file%3A%2F%2F%2Fc%3A%2Fa")]
    [InlineData("clash://install-config")]
    [InlineData("vless://id@edge.example:443?url=https%3A%2F%2Fsub.example%2Fa")]
    [InlineData("clash://install-config?url=https://a.example/1\nclash://install-config?url=https://a.example/2")]
    public void OtherTextIsNotAnAddress(string text) => Assert.Null(SubscriptionLink.Read(text));
}
