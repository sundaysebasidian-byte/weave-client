using System.Security.Cryptography;

namespace Weave.Windows.Core.Tests;

public sealed class LanConfirmationInputTests
{
    [Fact]
    public void AndroidWireVectorAndLocalizedConfirmationAgree()
    {
        // Synthetic link only. Same token/key byte fixture and plaintext hash as Android's LanTransferCodecTest.
        var key = Enumerable.Range(0, 32).Select(i => (byte)i).ToArray();
        var link = new LanTransferLink("192.168.1.20", 38422, "0123456789abcdef0123456789abcdef", key);
        var challenge = link.ConfirmationCode();
        Assert.Equal("645929", challenge);
        foreach (var input in new[] { "645929", "٦٤٥٩٢٩", "६४५९२९", "６４５９２９", "6٤५９2٩" })
        {
            Assert.Equal((6, false), LanConfirmationInput.Describe(input));
            Assert.True(LanConfirmationInput.Matches(input, challenge));
        }
        Assert.False(LanConfirmationInput.Matches("٦٤٥٩٢٠", challenge));

        var item = new TransferSubscription("工作订阅", "https://example.invalid/sub", "proxies:\n  - name: test\n    type: vless\n");
        var encoded = LanTransferCodec.Encode(new[] { item });
        Assert.Equal("3762f88e5dbbb4598b84219faf58fcbf7620607c08c51df1a218e9fb039040c1",
            Convert.ToHexString(SHA256.HashData(encoded)).ToLowerInvariant());
        Assert.Equal(item, Assert.Single(LanTransferCodec.Decode(encoded)));
    }

    [Fact]
    public void LeadingZeroAndAndroidOuterWhitespaceArePreserved()
    {
        const string expected = "001234";
        foreach (var input in new[] { "٠०१٢۳４", "\t٠٠١٢٣٤\r", "\u00a0００１２３４\u202f", "\u001c٠٠١٢٣٤\u001f" })
        {
            Assert.Equal((6, false), LanConfirmationInput.Describe(input));
            Assert.True(LanConfirmationInput.Matches(input, expected));
        }
        Assert.False(LanConfirmationInput.Matches("١٢٣٤", expected));
        Assert.False(LanConfirmationInput.Matches("٠٠١٢٣٤", "1234"));
        Assert.False(LanConfirmationInput.Matches("٠٠١٢٣٤", "٠٠١٢٣٤"));
    }

    [Fact]
    public void DraftProgressAndMatchShareTheSameDecimalRules()
    {
        Assert.Equal((0, false), LanConfirmationInput.Describe(null));
        Assert.Equal((0, false), LanConfirmationInput.Describe("  \t"));
        Assert.Equal((3, false), LanConfirmationInput.Describe("٠१2"));
        Assert.Equal((5, true), LanConfirmationInput.Describe("012²34"));
        Assert.Equal((6, true), LanConfirmationInput.Describe("001\u200b234"));
        foreach (var input in new[] {
            "00123", "0012345", "+001234", "-001234", "001 234", "001\u00a0234", "001\u0301234",
            "001\u200d234", "\u0085001234", "00123²", "00123④", "00123Ⅳ", "00123\U0001d7d2", "00123\ud800",
        })
            Assert.False(LanConfirmationInput.Matches(input, "001234"));
    }
}
