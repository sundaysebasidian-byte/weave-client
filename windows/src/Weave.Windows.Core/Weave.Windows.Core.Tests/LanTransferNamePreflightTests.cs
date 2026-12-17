using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class LanTransferNamePreflightTests
{
    [Fact]
    public void NameLimitFollowsStrictWireBytesWithoutChangingEligibleLabels()
    {
        foreach (var (name, over) in new[]
        {
            (new string('A', 320), false), (new string('A', 321), true),
            (new string('文', 106), false), (new string('文', 107), true),
            (new string('A', 316) + "🚀", false), (new string('A', 317) + "🚀", true),
            (new string('文', 79) + "🚀", false), ("Cafe\u0301 / 日本語", false)
        })
        {
            var row = new TransferSubscription(name, "clipboard:fixture", "synthetic text");
            Assert.Equal(over, LanTransferCodec.ExceedsNameByteLimit(row.Name));
            if (over)
                Assert.Throws<InvalidDataException>(() => LanTransferCodec.Encode(new[] { row }));
            else
                Assert.Equal(row, Assert.Single(LanTransferCodec.Decode(LanTransferCodec.Encode(new[] { row }))));
        }
    }

    [Fact]
    public void LongNameInMixedSelectionBlocksWithoutReclassifyingOtherFieldErrors()
    {
        var ordinary = new TransferSubscription("中文", "clipboard:fixture", "synthetic text");
        var tooLong = ordinary with { Name = new string('文', 107) };
        var invalidName = ordinary with { Name = new string('A', 321) + '\ud800' };
        var largePayload = ordinary with { Payload = new string('p', 5 * 1024 * 1024 + 1) };
        Assert.True(new[] { ordinary, tooLong }.Any(row => LanTransferCodec.ExceedsNameByteLimit(row.Name)));
        Assert.False(new[] { ordinary, invalidName, largePayload }.Any(row => LanTransferCodec.ExceedsNameByteLimit(row.Name)));
        Assert.Throws<EncoderFallbackException>(() => LanTransferCodec.Encode(new[] { invalidName }));
        Assert.Throws<InvalidDataException>(() => LanTransferCodec.Encode(new[] { largePayload }));
        Assert.Equal("中文", ordinary.Name);
        Assert.Equal(107, tooLong.Name.Length);
    }
}
