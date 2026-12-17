using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class LocalSubscriptionTextTests
{
    private static string Decode(byte[] content)
    {
        using var stream = new MemoryStream(content);
        return LocalSubscriptionText.Read(stream, 1024, CancellationToken.None);
    }

    [Fact]
    public void ValidTextAndExistingBomFormatsArePreserved()
    {
        const string config = "proxies:\r\n# 合成🌿\n";
        Assert.Equal(config, Decode(Encoding.UTF8.GetBytes(config)));
        foreach (var encoding in new Encoding[] {
            new UTF8Encoding(true), new UnicodeEncoding(false, true), new UnicodeEncoding(true, true),
            new UTF32Encoding(false, true), new UTF32Encoding(true, true)
        })
        {
            var bytes = encoding.GetPreamble().Concat(encoding.GetBytes(config)).ToArray();
            Assert.Equal(config, Decode(bytes));
            // Simulate leading BOM bytes arriving one at a time on a non-seekable source.
            using var fragments = new Chunked(bytes, maxChunk: 1);
            Assert.Equal(config, LocalSubscriptionText.Read(fragments, 1024, CancellationToken.None));
            Assert.Equal(bytes.Length, fragments.ReadBytes);
        }
        Assert.Equal("WVBK: normal text", Decode("WVBK: normal text"u8.ToArray()));
        var backing = Encoding.UTF8.GetBytes(config);
        var openCount = 0;
        var captured = LocalSubscriptionText.ReadSelected(() =>
        {
            ++openCount;
            return new MemoryStream(backing);
        }, 1024, CancellationToken.None);
        backing.AsSpan().Fill(0xff);
        Assert.Equal(1, openCount);
        Assert.Equal(config, captured);
    }

    [Fact]
    public void ByteLimitsAndCancellationWorkWithoutAFileOrSeekableStream()
    {
        using var five = new Chunked("hello");
        Assert.Equal("hello", LocalSubscriptionText.Read(five, 5, CancellationToken.None));
        Assert.Equal(5, five.ReadBytes);
        using var six = new Chunked(new string('x', 32 * 1024), maxChunk: 16384);
        Assert.Equal(L.T(LocalSubscriptionText.TooLarge), Assert.Throws<InvalidDataException>(() =>
            LocalSubscriptionText.Read(six, 5, CancellationToken.None)).Message);
        Assert.Equal(6, six.ReadBytes);
        using var lengthKnown = new MemoryStream("too big"u8.ToArray());
        Assert.Throws<InvalidDataException>(() => LocalSubscriptionText.Read(lengthKnown, 5, CancellationToken.None));
        Assert.Equal(0L, lengthKnown.Position);
        using var cancel = new CancellationTokenSource();
        cancel.Cancel();
        var opened = false;
        Assert.Throws<OperationCanceledException>(() => LocalSubscriptionText.ReadSelected(() =>
        {
            opened = true;
            return new MemoryStream();
        }, 10, cancel.Token));
        Assert.False(opened);
        using var reading = new CancellationTokenSource();
        Assert.Throws<OperationCanceledException>(() => LocalSubscriptionText.ReadSelected(
            () => new Chunked("hello", reading.Cancel), 10, reading.Token));
    }

    [Fact]
    public void EmptyAndMalformedUnicodeRejectBeforeTheSubscriptionParser()
    {
        foreach (var data in new[] { Array.Empty<byte>(), " \r\n\t"u8.ToArray(), new byte[] { 0xef, 0xbb, 0xbf } })
            Assert.Equal(L.T(LocalSubscriptionText.Empty), Assert.Throws<InvalidDataException>(() => Decode(data)).Message);

        foreach (var bytes in new byte[][] {
            [0xc3, 0x28], [0xef, 0xbb, 0xbf, 0xc3, 0x28],
            [0xff, 0xfe, 0, 0xd8], [0xfe, 0xff, 0xd8, 0],
            [0xff, 0xfe, 0, 0, 0, 0, 0x11, 0], [0, 0, 0xfe, 0xff, 0, 0x11, 0, 0]
        })
            Assert.Equal(L.T(LocalSubscriptionText.InvalidEncoding),
                Assert.Throws<InvalidDataException>(() => Decode(bytes)).Message);
    }

    [Fact]
    public void AndroidContainerMarkersAndIoErrorsHaveSafeDistinctFeedback()
    {
        foreach (var version in new byte[] { 1, 2 })
        {
            var marker = new byte[] { (byte)'W', (byte)'V', (byte)'B', (byte)'K', version, 0xff };
            var error = Assert.Throws<InvalidDataException>(() => Decode(marker));
            Assert.Equal(L.T(LocalSubscriptionText.Encrypted), error.Message);
            Assert.Null(error.InnerException);
        }

        const string privatePath = @"C:\example\do-not-show.private.txt";
        foreach (var failure in new Exception[] {
            new FileNotFoundException(privatePath), new IOException(privatePath), new UnauthorizedAccessException(privatePath)
        })
        {
            var error = Assert.Throws<InvalidDataException>(() =>
                LocalSubscriptionText.ReadSelected(() => throw failure, 100, CancellationToken.None));
            Assert.Equal(L.T(LocalSubscriptionText.Unreadable), error.Message);
            Assert.DoesNotContain(privatePath, error.Message);
            Assert.Null(error.InnerException);
        }
    }

    private sealed class Chunked(byte[] bytes, Action? afterRead = null, int maxChunk = 2) : MemoryStream(bytes)
    {
        internal Chunked(string text, Action? afterRead = null, int maxChunk = 2)
            : this(Encoding.UTF8.GetBytes(text), afterRead, maxChunk) { }
        internal int ReadBytes { get; private set; }
        public override bool CanSeek => false;
        public override int Read(byte[] buffer, int offset, int count)
        {
            var n = base.Read(buffer, offset, Math.Min(count, maxChunk));
            ReadBytes += n;
            afterRead?.Invoke();
            return n;
        }
    }
}
