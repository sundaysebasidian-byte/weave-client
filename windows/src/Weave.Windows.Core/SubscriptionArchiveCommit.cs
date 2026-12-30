using System.Security.Cryptography;
using System.Runtime.InteropServices;

namespace Weave.Windows.Core;

internal sealed record ArchiveCommitActions(
    Action<string, string, string> Replace, Action<string, string> PublishRestore, Action<string> DeleteRollback)
{
    internal static readonly ArchiveCommitActions System = new(
        (stage, target, rollback) => File.Replace(stage, target, rollback, ignoreMetadataErrors: false),
        SubscriptionArchiveCommit.PublishRecoveryLink, File.Delete);
}

internal sealed class ArchiveRecoveryException(string message, bool keepStage, Exception cause) : IOException(message, cause)
{
    internal bool KeepStage { get; } = keepStage;
}

internal static class SubscriptionArchiveCommit
{
    // Returns the previous archive's recovery path only when the new archive was
    // committed successfully, but removal of that private copy was not possible.
    internal static string? Commit(string stage, string target, CancellationToken token, ArchiveCommitActions? actions = null)
    {
        actions ??= ArchiveCommitActions.System;
        var original = ReadState(target, token);
        if (original is null)
        {
            token.ThrowIfCancellationRequested();
            File.Move(stage, target); // Create only; never replace an intervening new file.
            return null;
        }

        var directory = Path.GetDirectoryName(target)!;
        var rollback = Path.Combine(directory, $".weave-previous-{Guid.NewGuid():N}.zip");
        token.ThrowIfCancellationRequested(); // Last cancellable point before replacement.
        try { actions.Replace(stage, target, rollback); }
        catch (Exception failure) when (failure is IOException or UnauthorizedAccessException)
        {
            // ReplaceFileW 1175/1176 can leave both names unchanged; 1177 can move
            // the previous destination to the explicitly supplied rollback name.
            // Check actual file contents rather than assuming which step succeeded.
            var atTarget = Observe(target);
            var atRollback = Observe(rollback);
            if (IsOriginal(atTarget, original) && atRollback.Absent) throw;
            if (IsOriginal(atRollback, original))
            {
                if (atTarget.Absent && TryRestore(rollback, target, original, actions))
                {
                    if (TryDelete(rollback, actions)) throw new ArchiveRecoveryException(L.T("导出未完成；原文件已恢复。"), false, failure);
                    throw VerifiedRollback(rollback, failure);
                }
                // Never overwrite another file or delete the old bytes if restoring failed.
                throw VerifiedRollback(rollback, failure);
            }
            // Locked files can be uninspectable. Do not delete the only remaining
            // stage or a possible recovery file and then claim that recovery succeeded.
            throw new ArchiveRecoveryException(L.F($"导出状态未能确认。请保留目标文件并检查恢复路径 {rollback} 和暂存路径 {stage}。"),
                keepStage: true, failure);
        }
        return TryDelete(rollback, actions) ? null : rollback;
    }

    private static ArchiveRecoveryException VerifiedRollback(string path, Exception cause) =>
        new(L.F($"导出未能确认完成。原文件的恢复副本保存在：{path}"), keepStage: false, cause);

    // Link the old object back under its original name without overwriting anything.
    // Its existing ACL is retained. If the volume cannot link, keep the rollback path.
    private static bool TryRestore(string rollback, string target, byte[] original, ArchiveCommitActions actions)
    {
        try { actions.PublishRestore(rollback, target); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return false; }
        return IsOriginal(Observe(target), original);
    }

    internal static void PublishRecoveryLink(string rollback, string target)
    {
        if (!OperatingSystem.IsWindows() || !CreateHardLink(target, rollback, IntPtr.Zero))
            throw new IOException("The prior archive could not be linked back to the destination.");
    }

    [DllImport("kernel32.dll", EntryPoint = "CreateHardLinkW", ExactSpelling = true, CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateHardLink(string newName, string existingName, IntPtr securityAttributes);

    internal static void TryDeleteStage(string path)
    {
        try { File.Delete(path); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { /* Do not obscure a recovery receipt. */ }
    }

    private static bool TryDelete(string path, ArchiveCommitActions actions)
    {
        try { actions.DeleteRollback(path); return true; }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return false; }
    }

    private sealed record Observation(bool Absent, byte[]? Hash);
    private static bool IsOriginal(Observation state, byte[] old) => state.Hash is not null && state.Hash.AsSpan().SequenceEqual(old);
    private static Observation Observe(string path)
    {
        try { var hash = ReadState(path, default); return new(hash is null, hash); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return new(false, null); }
    }

    private static byte[]? ReadState(string path, CancellationToken token)
    {
        try
        {
            using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read,
                64 * 1024, FileOptions.SequentialScan);
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            var buffer = new byte[64 * 1024];
            int n;
            while ((n = file.Read(buffer, 0, buffer.Length)) > 0) { token.ThrowIfCancellationRequested(); hash.AppendData(buffer, 0, n); }
            return hash.GetHashAndReset();
        }
        catch (FileNotFoundException) { return null; }
        catch (DirectoryNotFoundException) { return null; }
    }
}
