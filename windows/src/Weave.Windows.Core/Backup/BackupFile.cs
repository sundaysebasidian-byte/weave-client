using System.Buffers.Binary;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace Weave.Windows.Core;

/// <summary>
/// The encrypted backup that the Android and Mac apps write too: "WVBK", version, PBKDF2 rounds, salt, nonce,
/// then AES-256-GCM over a ZIP of JSON files, with everything before it authenticated.
/// </summary>
internal static partial class BackupFile
{
    internal const int MinPassphrase = 8, MaxBytes = 64 * 1024 * 1024;
    private const int Rounds = 310_000, HeaderBytes = 4 + 1 + 4 + 16 + 12, TagBytes = 16, MaxEntryBytes = 32 * 1024 * 1024;
    private static readonly UTF8Encoding Utf8 = new(false, true);

    [GeneratedRegex(@"^[a-z0-9-]{1,40}\.json\z")]
    private static partial Regex EntryName();

    internal static byte[] Encrypt(IReadOnlyDictionary<string, string> entries, string passphrase)
    {
        RequirePassphrase(passphrase);
        using var archive = new MemoryStream();
        using (var zip = new ZipArchive(archive, ZipArchiveMode.Create, leaveOpen: true))
            foreach (var (name, text) in entries.OrderBy(entry => entry.Key, StringComparer.Ordinal))
            {
                var bytes = Utf8.GetBytes(text);
                if (bytes.Length > MaxEntryBytes) throw new InvalidDataException(L.T("备份内容过大"));
                var entry = zip.CreateEntry(name);
                entry.LastWriteTime = new DateTimeOffset(1980, 1, 1, 0, 0, 0, TimeSpan.Zero);
                using var stream = entry.Open();
                stream.Write(bytes);
            }
        var content = archive.GetBuffer().AsSpan(0, (int)archive.Length);
        if (content.Length > MaxBytes - HeaderBytes - TagBytes) throw new InvalidDataException(L.T("备份内容过大"));
        var file = new byte[HeaderBytes + content.Length + TagBytes];
        var header = file.AsSpan(0, HeaderBytes);
        "WVBK"u8.CopyTo(header);
        header[4] = 2;
        BinaryPrimitives.WriteInt32BigEndian(header[5..], Rounds);
        RandomNumberGenerator.Fill(header[9..]);
        var key = Key(passphrase, header, Rounds);
        try
        {
            using var cipher = new AesGcm(key, TagBytes);
            cipher.Encrypt(header[25..], content, file.AsSpan(HeaderBytes, content.Length), file.AsSpan(HeaderBytes + content.Length), header);
        }
        finally { CryptographicOperations.ZeroMemory(key); CryptographicOperations.ZeroMemory(content); }
        return file;
    }

    internal static Dictionary<string, string> Decrypt(ReadOnlySpan<byte> file, string passphrase)
    {
        if (file.Length > MaxBytes) throw new InvalidDataException(L.T("备份内容过大"));
        if (file.Length <= HeaderBytes + TagBytes || !file.StartsWith("WVBK"u8)) throw NotABackup();
        if (file[4] is not (1 or 2)) throw new InvalidDataException(L.T("这份备份来自更新的版本，请先更新 Weave。"));
        var header = file[..HeaderBytes];
        var rounds = BinaryPrimitives.ReadInt32BigEndian(header[5..]);
        if (rounds is < 100_000 or > 5_000_000) throw NotABackup();
        var content = new byte[file.Length - HeaderBytes - TagBytes];
        var key = Key(passphrase, header, rounds);
        try
        {
            using var cipher = new AesGcm(key, TagBytes);
            cipher.Decrypt(header[25..], file[HeaderBytes..^TagBytes], file[^TagBytes..], content, header);
            return Unpack(content);
        }
        catch (AuthenticationTagMismatchException) { throw new InvalidDataException(L.T("密码不对，或备份已损坏。")); }
        finally { CryptographicOperations.ZeroMemory(key); CryptographicOperations.ZeroMemory(content); }
    }

    private static Dictionary<string, string> Unpack(byte[] content)
    {
        var entries = new Dictionary<string, string>(StringComparer.Ordinal);
        try
        {
            using var zip = new ZipArchive(new MemoryStream(content), ZipArchiveMode.Read);
            if (zip.Entries.Count is 0 or > 64) throw NotABackup();
            var left = MaxBytes;
            foreach (var entry in zip.Entries)
            {
                if (!EntryName().IsMatch(entry.FullName) || entry.Length > Math.Min(left, MaxEntryBytes)) throw NotABackup();
                // The stated length is only a claim, so never read past it.
                var bytes = new byte[entry.Length];
                using var stream = entry.Open();
                stream.ReadExactly(bytes);
                if (stream.ReadByte() >= 0 || !entries.TryAdd(entry.FullName, Utf8.GetString(bytes))) throw NotABackup();
                left -= bytes.Length;
            }
        }
        catch (Exception error) when (error is EndOfStreamException or DecoderFallbackException or NotSupportedException) { throw NotABackup(); }
        return entries;
    }

    internal static void RequirePassphrase(string passphrase)
    {
        if (passphrase.Length < MinPassphrase) throw new InvalidDataException(L.F($"备份密码至少 {MinPassphrase} 个字符。"));
    }

    internal static InvalidDataException NotABackup() => new(L.T("这不是有效的 Weave 备份。"));

    private static byte[] Key(string passphrase, ReadOnlySpan<byte> header, int rounds) =>
        Rfc2898DeriveBytes.Pbkdf2(passphrase, header.Slice(9, 16), rounds, HashAlgorithmName.SHA256, 32);
}
