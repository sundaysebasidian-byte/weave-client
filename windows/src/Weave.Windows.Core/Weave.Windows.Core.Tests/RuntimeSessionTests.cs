namespace Weave.Windows.Core.Tests;

public sealed class RuntimeSessionTests : IDisposable
{
    private readonly string _root = Path.Combine(Path.GetTempPath(), "weave-runtime-test-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public void ActiveLeaseProtectsSessionUntilReleased()
    {
        using var session = RuntimeSession.Reserve(_root);
        Directory.CreateDirectory(session.DirectoryPath);
        File.WriteAllText(Path.Combine(session.DirectoryPath, "config.yaml"), "fixture");
        Assert.Equal(0, RuntimeSession.Recover(_root).Removed);
        Assert.True(Directory.Exists(session.DirectoryPath));
        session.Dispose();
        Assert.Equal(1, RuntimeSession.Recover(_root).Removed);
        Assert.False(Directory.Exists(session.DirectoryPath));
    }

    [Fact]
    public void UnknownFilesAreRetained()
    {
        using var session = RuntimeSession.Reserve(_root);
        Directory.CreateDirectory(session.DirectoryPath);
        var file = Path.Combine(session.DirectoryPath, "user-data.txt");
        File.WriteAllText(file, "retain");
        Assert.False(session.CleanupAfterCoreExit());
        session.Dispose();
        Assert.Equal(1, RuntimeSession.Recover(_root).Retained);
        Assert.Equal("retain", File.ReadAllText(file));
    }

    [Fact]
    public void ExistingUnknownFoldersAreNeverSwept()
    {
        var directory = Path.Combine(_root, Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(directory);
        File.WriteAllText(Path.Combine(directory, "config.yaml"), "legacy");
        Assert.Equal((0, 0), RuntimeSession.Recover(_root));
        Assert.True(Directory.Exists(directory));
    }

    [Fact]
    public void FinishedSessionRemovesJournalAndConfiguration()
    {
        using var session = RuntimeSession.Reserve(_root);
        Directory.CreateDirectory(Path.Combine(session.DirectoryPath, "providers"));
        File.WriteAllText(Path.Combine(session.DirectoryPath, "providers", "fixture.yaml"), "proxies: []");
        Assert.True(session.CleanupAfterCoreExit());
        Assert.Empty(Directory.EnumerateFileSystemEntries(_root));
    }

    [Fact]
    public void AlreadyOwnedRestrictedRuntimeRootIsTightenedWithoutASecondOwnerAssignment()
    {
        if (!OperatingSystem.IsWindows()) return;
        using var identity=System.Security.Principal.WindowsIdentity.GetCurrent();
        var user=identity.User!;
        var info=Directory.CreateDirectory(_root);
        var acl=new System.Security.AccessControl.DirectorySecurity();
        acl.SetOwner(user); acl.SetAccessRuleProtection(true,false);
        acl.AddAccessRule(new System.Security.AccessControl.FileSystemAccessRule(user,
            System.Security.AccessControl.FileSystemRights.Modify,
            System.Security.AccessControl.InheritanceFlags.ContainerInherit | System.Security.AccessControl.InheritanceFlags.ObjectInherit,
            System.Security.AccessControl.PropagationFlags.None,System.Security.AccessControl.AccessControlType.Allow));
        info.SetAccessControl(acl);
        using var session=RuntimeSession.Reserve(_root);
        var after=info.GetAccessControl(System.Security.AccessControl.AccessControlSections.Owner | System.Security.AccessControl.AccessControlSections.Access);
        Assert.Equal(user, after.GetOwner(typeof(System.Security.Principal.SecurityIdentifier)));
        Assert.True(after.AreAccessRulesProtected);
        var sole=Assert.Single(after.GetAccessRules(true,true,typeof(System.Security.Principal.SecurityIdentifier)).Cast<System.Security.AccessControl.FileSystemAccessRule>());
        Assert.Equal(user, sole.IdentityReference);
        Assert.Equal(System.Security.AccessControl.FileSystemRights.FullControl, sole.FileSystemRights);
        Assert.True(session.CleanupAfterCoreExit());
    }

    [Fact]
    public void FinishedCleanupIsIdempotent()
    {
        using var session = RuntimeSession.Reserve(_root);
        Directory.CreateDirectory(session.DirectoryPath);
        Assert.True(session.CleanupAfterCoreExit());
        Assert.True(session.CleanupAfterCoreExit());
        Assert.Empty(Directory.GetFileSystemEntries(_root));
    }

    [Fact]
    public async Task ConfirmedExitedSessionRetriesTemporaryWindowsFileSharingLock()
    {
        if (!OperatingSystem.IsWindows()) return; // Win32 delete sharing differs from POSIX unlink.
        using var session = RuntimeSession.Reserve(_root);
        Directory.CreateDirectory(session.DirectoryPath);
        var config = Path.Combine(session.DirectoryPath, "config.yaml");
        File.WriteAllText(config, "test only");
        using var hold = new FileStream(config, FileMode.Open, FileAccess.Read, FileShare.Read);
        var cleanup = session.CleanupAfterCoreExitAsync();
        Assert.False(cleanup.IsCompleted);
        Assert.Equal((0,1), RuntimeSession.Recover(_root)); // lease stays exclusive while the tree is locked
        hold.Dispose();
        Assert.True(await cleanup);
        Assert.Empty(Directory.GetFileSystemEntries(_root));
    }

    public void Dispose() { if (Directory.Exists(_root)) Directory.Delete(_root, true); }
}
