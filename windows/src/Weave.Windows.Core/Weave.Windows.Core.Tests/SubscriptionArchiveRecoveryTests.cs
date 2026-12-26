using System.IO.Compression;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionArchiveRecoveryTests : IDisposable
{
    private readonly string directory = Path.Combine(Path.GetTempPath(), "weave-recovery-" + Guid.NewGuid().ToString("N"));
    private string Target => Path.Combine(directory, "old.zip");
    private string[] Rollbacks => Directory.GetFiles(directory, ".weave-previous-*.zip");
    private string[] Stages => Directory.GetFiles(directory, "*.pending");
    private readonly byte[] old;
    public SubscriptionArchiveRecoveryTests()
    {
        Directory.CreateDirectory(directory);
        using (var z = ZipFile.Open(Target, ZipArchiveMode.Create))
        using (var w = new StreamWriter(z.CreateEntry("prior.yaml").Open())) w.Write("original");
        old = File.ReadAllBytes(Target);
    }
    public void Dispose() => Directory.Delete(directory, true);
    private static IOException NativeError(int code) => new($"Injected commit failure {code}", unchecked((int)0x80070000) | code);
    private string? Write(ArchiveCommitActions actions) => SubscriptionArchiveExport.Write(Target, ["new provider"], default, actions);
    private static ArchiveCommitActions Moved => ArchiveCommitActions.System with
    {
        Replace = (_, target, rollback) => { File.Move(target, rollback); throw NativeError(1177); }
    };
    [Theory] [InlineData(1175)] [InlineData(1176)] [InlineData(32)]
    public void ReplaceFailsWithoutRenameKeepsOriginalAndCleansOnlyStage(int error)
    {
        var ex = Assert.Throws<IOException>(() => Write(ArchiveCommitActions.System with
        { Replace = (_, _, _) => throw NativeError(error) }));
        Assert.Equal(error, ex.HResult & 65535);
        Assert.Equal(old, File.ReadAllBytes(Target)); Assert.Empty(Stages); Assert.Empty(Rollbacks);
    }

    [Fact] public void OriginalRelocatedIsRestoredBeforeVerifiedRollbackIsRemoved()
    {
        // The normal Windows implementation publishes a no-overwrite hard link on NTFS.
        var actions = OperatingSystem.IsWindows() ? Moved : Moved with { PublishRestore = (source,target) => File.Copy(source,target) };
        var ex = Assert.Throws<ArchiveRecoveryException>(() => Write(actions));
        Assert.False(ex.KeepStage); Assert.Equal(old, File.ReadAllBytes(Target));
        Assert.Empty(Rollbacks); Assert.Empty(Stages);
    }

    [Theory] [InlineData(false)] [InlineData(true)]
    public void IfRestoreCannotPublishItRetainsVerifiedOldArchiveAndReportsItsName(bool appeared)
    {
        var ex=Assert.Throws<ArchiveRecoveryException>(()=>Write(Moved with
        {
            PublishRestore = (_,target) => { if(appeared) File.WriteAllText(target,"other writer"); throw NativeError(5); }
        }));
        var recovery=Assert.Single(Rollbacks); Assert.Contains(recovery,ex.Message);
        Assert.False(ex.KeepStage); Assert.Equal(old,File.ReadAllBytes(recovery)); Assert.Empty(Stages);
        if(appeared) Assert.Equal("other writer",File.ReadAllText(Target)); else Assert.False(File.Exists(Target));
    }

    [Fact] public void OccupiedTargetAfterPartialCommitIsNotOverwritten()
    {
        var ex=Assert.Throws<ArchiveRecoveryException>(()=>Write(Moved with
        {
            Replace = (_,target,rollback) => { File.Move(target,rollback); File.WriteAllText(target,"intervening"); throw NativeError(1177); },
            PublishRestore = (_,_) => throw new InvalidOperationException("Must not be called")
        }));
        var recovery=Assert.Single(Rollbacks); Assert.Contains(recovery,ex.Message);
        Assert.Equal(old,File.ReadAllBytes(recovery)); Assert.Equal("intervening", File.ReadAllText(Target)); Assert.Empty(Stages);
    }

    [Fact] public void FailedRestoreReadbackDoesNotDeleteVerifiedOldArchive()
    {
        var ex=Assert.Throws<ArchiveRecoveryException>(()=>Write(Moved with
        { PublishRestore = (_,target) => File.WriteAllText(target,"unexpected contents") }));
        var recovery=Assert.Single(Rollbacks); Assert.Equal(old,File.ReadAllBytes(recovery)); Assert.Contains(recovery,ex.Message);
        Assert.Equal("unexpected contents",File.ReadAllText(Target)); Assert.Empty(Stages);
    }

    [Theory] [InlineData(true)] [InlineData(false)]
    public void UnknownReplacementStateKeepsStageAndDoesNotGuessWhichFileIsSafe(bool suspectRollback)
    {
        string? recoveryPath=null;
        var ex=Assert.Throws<ArchiveRecoveryException>(()=>Write(Moved with
        {
            Replace = (_,target,rollback) =>
            {
                recoveryPath=rollback; File.Move(target,Path.Combine(directory,"external-original"));
                if(suspectRollback) File.WriteAllText(rollback,"not the original");
                throw NativeError(1177);
            }
        }));
        var stage=Assert.Single(Stages); Assert.True(ex.KeepStage); Assert.Contains(stage,ex.Message); Assert.Contains(recoveryPath!,ex.Message);
        if(suspectRollback) Assert.Equal("not the original",File.ReadAllText(Assert.Single(Rollbacks))); else Assert.Empty(Rollbacks);
        using var zip=ZipFile.OpenRead(stage); Assert.Equal("subscription-1.yaml",Assert.Single(zip.Entries).FullName);
        Assert.Equal(old,File.ReadAllBytes(Path.Combine(directory,"external-original")));
    }

    [Fact] public void SuccessfulCommitWithLockedRollbackReportsRetainedPriorCopyNotFailure()
    {
        var recovery=Write(ArchiveCommitActions.System with { DeleteRollback = _ => throw NativeError(32) });
        Assert.Equal(Assert.Single(Rollbacks),recovery); Assert.Equal(old,File.ReadAllBytes(recovery!)); Assert.Empty(Stages);
        using var zip=ZipFile.OpenRead(Target); using var reader = new StreamReader(Assert.Single(zip.Entries).Open()); Assert.Equal("new provider",reader.ReadToEnd());
    }

    [Fact] public void OrdinaryOverwriteCommitsAndRemovesOnlyItsOwnRollback()
    {
        var unrelated=Path.Combine(directory,".weave-previous-unrelated.zip"); File.WriteAllText(unrelated,"keep");
        Assert.Null(Write(ArchiveCommitActions.System)); Assert.Equal(unrelated,Assert.Single(Rollbacks));
        Assert.Equal("keep",File.ReadAllText(unrelated)); Assert.Empty(Stages);
        using var zip=ZipFile.OpenRead(Target); Assert.Equal("subscription-1.yaml",Assert.Single(zip.Entries).FullName);
    }
}
