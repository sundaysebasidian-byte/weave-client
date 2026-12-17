using System.Text;

namespace Weave.Windows.Core;

/// <summary>Bounded text preflight for one already selected local subscription file. No network or parsing side effects.</summary>
internal static class LocalSubscriptionText
{
    internal const string Unreadable = "无法读取所选订阅文件。请检查文件是否仍在原位置，以及是否有读取权限。";
    internal const string TooLarge = "所选订阅文件超过 5 MiB。请使用较小的 Clash/Mihomo 配置。";
    internal const string InvalidEncoding = "订阅文件编码无效。请重新保存为 UTF-8 文本后再导入。";
    internal const string Empty = "所选订阅文件没有内容。";
    internal const string Encrypted = "这看起来是 Weave 加密文件。普通订阅导入打不开，请在支持加密文件的 Weave 客户端中打开。";

    private static readonly UTF8Encoding Utf8 = new(false, true);
    private static readonly UnicodeEncoding Utf16Le = new(false, false, true);
    private static readonly UnicodeEncoding Utf16Be = new(true, false, true);
    private static readonly UTF32Encoding Utf32Le = new(false, false, true);
    private static readonly UTF32Encoding Utf32Be = new(true, false, true);

    internal static string ReadSelected(Func<Stream> open, int maxBytes, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        try
        {
            using var stream = open();
            return Read(stream, maxBytes, token);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            // Platform errors can include the raw absolute path. Avoid copying the message or exception.
            token.ThrowIfCancellationRequested();
            throw new InvalidDataException(L.T(Unreadable));
        }
    }

    internal static string Read(Stream stream, int maxBytes, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (stream.CanSeek && stream.Length - stream.Position > maxBytes)
            throw new InvalidDataException(L.T(TooLarge));

        using var memory = new MemoryStream();
        var buffer = new byte[16384];
        while (true)
        {
            // One byte past the bound is enough to distinguish exact-limit EOF on a non-seekable stream.
            var available = (int)Math.Min(buffer.Length, maxBytes + 1L - memory.Length);
            token.ThrowIfCancellationRequested();
            var count = stream.Read(buffer, 0, available);
            token.ThrowIfCancellationRequested();
            if (count == 0) break;
            if (memory.Length + count > maxBytes) throw new InvalidDataException(L.T(TooLarge));
            memory.Write(buffer, 0, count);
        }

        return Decode(memory.GetBuffer().AsSpan(0, (int)memory.Length));
    }

    private static string Decode(ReadOnlySpan<byte> bytes)
    {
        // Android backup and encrypted subscription files share this marker, but the header is not proof of authenticity.
        if (bytes.Length >= 5 && bytes.StartsWith("WVBK"u8) && bytes[4] is 1 or 2)
            throw new InvalidDataException(L.T(Encrypted));

        Encoding encoding = Utf8;
        var prefix = 0;
        if (bytes.StartsWith(new byte[] { 0xff, 0xfe, 0, 0 })) { encoding = Utf32Le; prefix = 4; }
        else if (bytes.StartsWith(new byte[] { 0, 0, 0xfe, 0xff })) { encoding = Utf32Be; prefix = 4; }
        else if (bytes.StartsWith(new byte[] { 0xef, 0xbb, 0xbf })) { prefix = 3; }
        else if (bytes.StartsWith(new byte[] { 0xff, 0xfe })) { encoding = Utf16Le; prefix = 2; }
        else if (bytes.StartsWith(new byte[] { 0xfe, 0xff })) { encoding = Utf16Be; prefix = 2; }
        string text;
        try { text = encoding.GetString(bytes[prefix..]); }
        catch (DecoderFallbackException) { throw new InvalidDataException(L.T(InvalidEncoding)); }
        if (string.IsNullOrWhiteSpace(text)) throw new InvalidDataException(L.T(Empty));
        return text;
    }
}
