using System.Buffers.Binary;
using System.Globalization;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;

namespace Weave.Windows.Core;

// Windows portable exports contain only provider YAML, not refresh links,
// original profile names, app rules, or device settings.
internal sealed record ArchivedProvider(int Number, string OriginalYaml, SubscriptionRecord Parsed)
{
    internal bool IsIn(IReadOnlySet<string> contents) =>
        contents.Contains(OriginalYaml) || contents.Contains(Parsed.ProviderYaml);
}

internal static class PortableSubscriptionArchive
{
    internal const int MaxEntries = 128;
    internal const int MaxExpandedBytes = 32 * 1024 * 1024;
    private static readonly UTF8Encoding Utf8 = new(false, true);
    internal static IReadOnlyList<ArchivedProvider> Read(string path, SubscriptionImporter importer, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        using var file = File.OpenRead(path);
        if (file.Length > MaxExpandedBytes + 1024 * 1024) throw TooLarge();
        // Our export format uses a classic, single-volume end record and no ZIP
        // comment. Bound even the central directory before asking ZipArchive to parse it.
        Span<byte> end = stackalloc byte[22];
        if (file.Length < end.Length) throw NotPortable();
        file.Seek(-end.Length, SeekOrigin.End);
        file.ReadExactly(end);
        if (BinaryPrimitives.ReadUInt32LittleEndian(end) != 0x06054b50 ||
            BinaryPrimitives.ReadUInt32LittleEndian(end[4..]) != 0 ||
            BinaryPrimitives.ReadUInt16LittleEndian(end[8..]) != BinaryPrimitives.ReadUInt16LittleEndian(end[10..]) ||
            BinaryPrimitives.ReadUInt16LittleEndian(end[20..]) != 0) throw NotPortable();
        var count = BinaryPrimitives.ReadUInt16LittleEndian(end[10..]);
        var directorySize = BinaryPrimitives.ReadUInt32LittleEndian(end[12..]);
        if (count > MaxEntries || directorySize > 64 * 1024) throw TooLarge();
        if ((long)directorySize + BinaryPrimitives.ReadUInt32LittleEndian(end[16..]) != file.Length - end.Length) throw NotPortable();
        file.Position = 0;
        using var zip = new ZipArchive(file, ZipArchiveMode.Read);
        return Read(zip, Path.GetFileNameWithoutExtension(path), importer, token);
    }

    internal static IReadOnlyList<ArchivedProvider> Read(ZipArchive zip, string displayName, SubscriptionImporter importer, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (zip.Entries.Count > MaxEntries) throw TooLarge();
        if (zip.Entries.Count == 0) throw NotPortable();
        var entries = new ZipArchiveEntry?[zip.Entries.Count];
        long expanded = 0;
        foreach (var e in zip.Entries)
        {
            var n = e.FullName;
            if (!n.StartsWith("subscription-", StringComparison.Ordinal) || !n.EndsWith(".yaml", StringComparison.Ordinal) ||
                !int.TryParse(n.AsSpan(13, n.Length - 18), NumberStyles.None, CultureInfo.InvariantCulture, out int i) ||
                i < 1 || i > entries.Length || n != FormattableString.Invariant($"subscription-{i}.yaml") || entries[i - 1] is not null)
                throw NotPortable();
            if (e.Length > SubscriptionImporter.MaxBytes || e.Length > MaxExpandedBytes - expanded) throw TooLarge();
            expanded += e.Length;
            entries[i - 1] = e;
        }
        var result = new List<ArchivedProvider>(entries.Length);
        int readTotal = 0;
        var buffer = new byte[16384];
        for (int index = 0; index < entries.Length; index++)
        {
            token.ThrowIfCancellationRequested();
            var entry = entries[index] ?? throw NotPortable();
            using var input = entry.Open();
            using var bytes = new MemoryStream((int)entry.Length);
            int count;
            while ((count = input.Read(buffer, 0, buffer.Length)) > 0)
            {
                token.ThrowIfCancellationRequested();
                if (bytes.Length + count > SubscriptionImporter.MaxBytes || count > MaxExpandedBytes - readTotal) throw TooLarge();
                bytes.Write(buffer, 0, count);
                readTotal += count;
            }
            if (bytes.Length != entry.Length) throw NotPortable();
            var raw = bytes.GetBuffer().AsSpan(0, (int)bytes.Length);
            string payload;
            try { payload = Utf8.GetString(raw); } catch (DecoderFallbackException) { throw NotPortable(); }
            // Local archive identities contain no private filenames/refresh URLs. Identical
            // provider snapshots have a stable identity even if the ZIP file is renamed.
            string source = "portable:" + Convert.ToHexString(SHA256.HashData(raw)).ToLowerInvariant();
            var number = index + 1;
            var name = entries.Length == 1 ? displayName : $"{displayName} ({number})";
            try
            {
                var parsed = importer.ImportText(name, source, payload);
                _ = ProxyProviderSecurity.Validate(parsed);
                result.Add(new(number, payload, parsed));
            }
            catch (Exception ex) when (ex is InvalidDataException or YamlDotNet.Core.YamlException or FormatException)
            {
                // Do not display parser messages which could include an embedded node credential.
                throw new InvalidDataException(L.F($"第 {number} 份节点配置无效或不受支持。没有添加任何订阅。"));
            }
        }
        token.ThrowIfCancellationRequested();
        return result;
    }
    private static InvalidDataException NotPortable() =>
        new(L.T("这不是 Weave Windows 订阅导出包。请解压后选择有效的 YAML 文件。"));
    private static InvalidDataException TooLarge() =>
        new(L.T("此导出包超出直接导入限制：最多 128 份，每份 5 MiB，合计 32 MiB。可解压后分批导入。"));
}
