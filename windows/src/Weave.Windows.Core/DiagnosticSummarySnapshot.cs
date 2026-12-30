using System.Text;

namespace Weave.Windows.Core;

/// <summary>Frozen, allowlisted report. Saving cannot replace an existing file.</summary>
public sealed class DiagnosticSummarySnapshot
{
    internal DiagnosticSummarySnapshot(string text) => Text = text;
    public string Text { get; }

    public void SaveNew(string path, CancellationToken cancellationToken = default) =>
        SaveNew(path, cancellationToken, beforeCommit: null);

    // Internal deterministic seam for the real-file commit-boundary tests, never supplied by the UI.
    internal void SaveNew(string path, CancellationToken cancellationToken, Action? beforeCommit)
    {
        cancellationToken.ThrowIfCancellationRequested();
        path = Path.GetFullPath(path);
        if (!Path.GetExtension(path).Equals(".txt", StringComparison.OrdinalIgnoreCase) ||
            Path.GetFileName(path).Contains(':'))
            throw new ArgumentException("A new .txt file is required.", nameof(path));

        // The native picker chooses an existing directory. Do not create directories.
        // Same-directory staging plus a non-overwriting move keeps existing files intact.
        var stage = Path.Combine(Path.GetDirectoryName(path)!, $".weave-summary-{Guid.NewGuid():N}.pending");
        var bytes = Encoding.UTF8.GetBytes(Text);
        var ownsStage = false;
        try
        {
            using (var output = new FileStream(stage, FileMode.CreateNew, FileAccess.Write, FileShare.None,
                       4096, FileOptions.WriteThrough))
            {
                ownsStage = true;
                output.Write(bytes);
                output.Flush(flushToDisk: true);
            }
            if (!File.ReadAllBytes(stage).AsSpan().SequenceEqual(bytes))
                throw new IOException("Diagnostic report staging verification failed.");
            beforeCommit?.Invoke();
            cancellationToken.ThrowIfCancellationRequested();
            // Do not use AtomicFile.WriteAllBytes, which intentionally replaces existing records.
            // The no-overwrite commit is authoritative even if another process created the target.
            File.Move(stage, path, overwrite: false);
            ownsStage = false;
        }
        finally
        {
            if (ownsStage)
            {
                try { File.Delete(stage); }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
            }
        }
    }
}
