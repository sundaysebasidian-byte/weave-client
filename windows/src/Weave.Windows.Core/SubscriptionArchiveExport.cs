using System.IO.Compression;
using System.Text;

namespace Weave.Windows.Core;

/// <summary>Only replace a selected ZIP after all selected provider texts have been written and read back.</summary>
internal static class SubscriptionArchiveExport
{
    private const int ChunkSize = 8192;
    private static readonly UTF8Encoding Utf8 = new(false, true);

    internal static string? Write(string destination, IReadOnlyList<string> providers, CancellationToken token, ArchiveCommitActions? actions = null)
    {
        if (providers.Count == 0) throw new ArgumentException("No subscriptions selected.", nameof(providers));
        token.ThrowIfCancellationRequested();
        var path = Path.GetFullPath(destination);
        var pending = Path.Combine(Path.GetDirectoryName(path)!, $".weave-export-{Guid.NewGuid():N}.pending");
        bool created = false, committed = false, keepStage = false;
        try
        {
            using (var file = new FileStream(pending, FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None))
            {
                created = true;
                using (var zip = new ZipArchive(file, ZipArchiveMode.Create, leaveOpen: true))
                {
                    for (int i = 0; i < providers.Count; i++)
                    {
                        token.ThrowIfCancellationRequested();
                        string text = providers[i];
                        using var writer = new StreamWriter(zip.CreateEntry(EntryName(i)).Open(), Utf8);
                        for (int at = 0; at < text.Length; at += ChunkSize)
                        {
                            token.ThrowIfCancellationRequested();
                            writer.Write(text.AsSpan(at, Math.Min(ChunkSize, text.Length - at)));
                        }
                    }
                }
                token.ThrowIfCancellationRequested();
                file.Flush(flushToDisk: true);
                file.Position = 0;
                Verify(file, providers, token);
            }
            token.ThrowIfCancellationRequested();
            var cleanupWarning = SubscriptionArchiveCommit.Commit(pending, path, token, actions);
            committed = true;
            return cleanupWarning;
        }
        catch (ArchiveRecoveryException failure)
        {
            keepStage = failure.KeepStage;
            throw;
        }
        finally
        {
            if (created && !committed && !keepStage)
                SubscriptionArchiveCommit.TryDeleteStage(pending);
        }
    }

    internal static void Verify(Stream file, IReadOnlyList<string> providers, CancellationToken token)
    {
        using var zip = new ZipArchive(file, ZipArchiveMode.Read, leaveOpen: true);
        if (zip.Entries.Count != providers.Count) throw new InvalidDataException("Incomplete subscription archive.");
        var buffer = new char[ChunkSize];
        for (int i = 0; i < providers.Count; i++)
        {
            token.ThrowIfCancellationRequested();
            var entry = zip.Entries[i];
            if (entry.FullName != EntryName(i)) throw new InvalidDataException("Unexpected subscription archive entry.");
            string expected = providers[i];
            using var reader = new StreamReader(entry.Open(), Utf8, detectEncodingFromByteOrderMarks: false);
            int offset = 0, n;
            while ((n = reader.Read(buffer, 0, buffer.Length)) != 0)
            {
                token.ThrowIfCancellationRequested();
                if (n > expected.Length - offset || !buffer.AsSpan(0, n).SequenceEqual(expected.AsSpan(offset, n)))
                    throw new InvalidDataException("Subscription archive contents do not match.");
                offset += n;
            }
            if (offset != expected.Length) throw new InvalidDataException("Incomplete subscription archive entry.");
        }
    }

    private static string EntryName(int index) => FormattableString.Invariant($"subscription-{index + 1}.yaml");
}
