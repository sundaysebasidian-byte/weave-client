namespace Weave.Windows.Core.Tests;

public class SystemProxyEvidenceTests
{
    [Theory]
    [InlineData(null, "None")]
    [InlineData("  ", "None")]
    [InlineData("127.0.0.1:49152", "Weave")]
    [InlineData("127.0.0.1:4915", "Other")]
    [InlineData("127.0.0.12:49152", "Other")]
    [InlineData("work.example:8080", "Other")]
    [InlineData("https=127.0.0.1:49152; HTTP=127.0.0.1:49152", "Weave")]
    [InlineData("https=127.0.0.1:49152;http=work.example:8080", "Other")]
    [InlineData("https=127.0.0.1:49152", "Unknown")]
    [InlineData("http=127.0.0.1:49152;https=127.0.0.1:49152;unknown=bad", "Unknown")]
    [InlineData("https=work.example:80;https=127.0.0.1:49152;http=127.0.0.1:49152", "Unknown")]
    [InlineData("https=127.0.0.1:49152;http=https://work.example:80", "Unknown")]
    [InlineData("127.0.0.1:49152;work.example:80", "Unknown")]
    [InlineData("name:secret@work.example:80", "Unknown")]
    [InlineData("127.0.0.1:99999", "Unknown")]
    public void ClassifiesOnlyUnambiguousManualSettings(string? raw, string expected)
    {
        foreach (var automatic in new[]{false,true})
        {
            var result=SystemProxyEvidence.Inspect(49152,raw,automatic);
            Assert.Equal(expected,result.Manual.ToString()); Assert.Equal(automatic,result.Automatic);
            Assert.DoesNotContain("work.example",result.ToString()); Assert.DoesNotContain("secret",result.ToString());
        }
    }

    [Fact]
    public void ClosingADialogDoesNotTurnTheConnectionOff()
    {
        Assert.Equal("Close",L.Translate("关闭面板","en"));
        Assert.Equal("Off",L.Translate("关闭","en"));
    }

    [Fact]
    public void InvalidPortOrUnboundedInputRemainsUnknown()
    {
        Assert.Equal(ManualWebProxy.Unknown,SystemProxyEvidence.Inspect(0,"127.0.0.1:0",false).Manual);
        Assert.Equal(ManualWebProxy.Unknown,SystemProxyEvidence.Inspect(1,new string('x',8193),false).Manual);
    }
}
