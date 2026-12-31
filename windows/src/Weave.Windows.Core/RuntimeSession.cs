using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;

namespace Weave.Windows.Core;

/// <summary>A private, versioned session with an exclusive lease; legacy/unknown files are never swept.</summary>
public sealed class RuntimeSession : IDisposable
{
    private const string Marker = "weave-runtime-v1";
    private readonly string _leasePath;
    private FileStream? _lease;
    private bool _treeRemoved;
    public string DirectoryPath { get; }

    private RuntimeSession(string root, string id, FileStream lease)
    {
        DirectoryPath = Path.Combine(root, id);
        _leasePath = Path.Combine(root, id + ".session");
        _lease = lease;
    }

    public static RuntimeSession Reserve(string root)
    {
        root = Path.GetFullPath(root);
        PrepareRoot(root);
        var id = Guid.NewGuid().ToString("N");
        var lease = new FileStream(Path.Combine(root, id + ".session"), FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None);
        try
        {
            lease.Write(Encoding.ASCII.GetBytes(Marker));
            lease.Flush(flushToDisk: true);
            return new RuntimeSession(root, id, lease);
        }
        catch { lease.Dispose(); throw; }
    }

    public bool CleanupAfterCoreExit()
    {
        if (!_treeRemoved)
        {
            if (_lease is null) throw new ObjectDisposedException(nameof(RuntimeSession));
            if (!HasOnlyRuntimeFiles(DirectoryPath)) return false;
            if (Directory.Exists(DirectoryPath)) Directory.Delete(DirectoryPath, recursive: true);
            _treeRemoved = true;
            Dispose();
        }
        File.Delete(_leasePath);
        return true;
    }

    // Windows can leave a short-lived file mapping after the owned process has
    // exited. Retry only the same owned tree and never retry an unknown entry.
    internal async Task<bool> CleanupAfterCoreExitAsync()
    {
        for (var attempt = 0; ; attempt++)
        {
            try { return CleanupAfterCoreExit(); }
            catch (Exception ex) when (attempt < 4 && ex is IOException or UnauthorizedAccessException)
            { await Task.Delay(50 << attempt).ConfigureAwait(false); }
        }
    }

    public static (int Removed, int Retained) Recover(string root)
    {
        if (!Directory.Exists(root)) return (0, 0);
        if (IsLink(root)) return (0, 1);
        var removed = 0;
        var retained = 0;
        foreach (var path in Directory.EnumerateFiles(root, "*.session"))
        {
            var id = Path.GetFileNameWithoutExtension(path);
            if (!Guid.TryParseExact(id, "N", out _) || IsLink(path)) continue;
            try
            {
                using (var lease = new FileStream(path, FileMode.Open, FileAccess.ReadWrite, FileShare.None))
                {
                    var bytes = new byte[64];
                    var count = lease.Read(bytes);
                    var directory = Path.Combine(root, id);
                    if (Encoding.ASCII.GetString(bytes, 0, count) != Marker || !HasOnlyRuntimeFiles(directory))
                    { retained++; continue; }
                    if (Directory.Exists(directory)) Directory.Delete(directory, recursive: true);
                }
                File.Delete(path);
                removed++;
            }
            catch (IOException) { retained++; } // An active lease or a file still mapped by the core.
            catch (UnauthorizedAccessException) { retained++; }
        }
        return (removed, retained);
    }

    public void Dispose()
    {
        _lease?.Dispose();
        _lease = null;
    }

    private static bool HasOnlyRuntimeFiles(string directory)
    {
        if (!Directory.Exists(directory)) return !File.Exists(directory);
        if (IsLink(directory)) return false;
        foreach (var path in Directory.EnumerateFileSystemEntries(directory))
        {
            if (IsLink(path)) return false;
            if (Path.GetFileName(path) == "providers" && Directory.Exists(path))
            {
                if (Directory.EnumerateFileSystemEntries(path).Any(file => IsLink(file) || Directory.Exists(file) || Path.GetExtension(file) != ".yaml")) return false;
            }
            else if (Directory.Exists(path) || Path.GetFileName(path) is not ("config.yaml" or "cache.db" or "GeoIP.dat" or "GeoSite.dat")) return false;
        }
        return true;
    }

    private static bool IsLink(string path) => (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0;

    private static void PrepareRoot(string root)
    {
        if (OperatingSystem.IsWindows())
        {
            using var identity = WindowsIdentity.GetCurrent();
            var user = identity.User ?? throw new IOException("Cannot identify the session owner.");
            var directory = new DirectoryInfo(root);
            if (!directory.Exists)
            {
                // Specify the private descriptor when creating the actual
                // directory, instead of creating a broad inherited folder
                // and then attempting to change its owner.
                Directory.CreateDirectory(directory.Parent!.FullName);
                var creation = PrivateDacl(user);
                creation.SetOwner(user);
                creation.CreateDirectory(root);
            }
            if (IsLink(root)) throw new IOException("Runtime root must not be a symbolic link.");
            var current = directory.GetAccessControl(AccessControlSections.Owner | AccessControlSections.Access);
            if (current.GetOwner(typeof(SecurityIdentifier)) is not SecurityIdentifier owner || owner != user)
                throw new UnauthorizedAccessException(L.T("会话目录不属于当前账户，未修改目录权限。请检查原安装和会话目录。"));
            if (!IsPrivate(current, user))
            {
                // Setting Owner even to the already-current owner requires
                // WRITE_OWNER, not implied by ownership. Actual newly-created
                // ordinary directories can inherit Modify only. Updating
                // the DACL alone is the required, narrower operation.
                directory.SetAccessControl(PrivateDacl(user));
            }
            if (IsLink(root) || !IsPrivate(directory.GetAccessControl(AccessControlSections.Owner | AccessControlSections.Access), user))
                throw new UnauthorizedAccessException(L.T("无法确认会话目录的私有权限，未创建连接配置。"));
        }
        else
        {
            Directory.CreateDirectory(root);
            if (IsLink(root)) throw new IOException("Runtime root must not be a symbolic link.");
            File.SetUnixFileMode(root, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        }

        [System.Runtime.Versioning.SupportedOSPlatform("windows")]
        static DirectorySecurity PrivateDacl(SecurityIdentifier user)
        {
            var security = new DirectorySecurity();
            security.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
            security.AddAccessRule(new FileSystemAccessRule(user, FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
            return security;
        }

        [System.Runtime.Versioning.SupportedOSPlatform("windows")]
        static bool IsPrivate(DirectorySecurity security, SecurityIdentifier user)
        {
            if (!security.AreAccessRulesProtected ||
                security.GetOwner(typeof(SecurityIdentifier)) is not SecurityIdentifier owner || owner != user ||
                new RawSecurityDescriptor(security.GetSecurityDescriptorBinaryForm(), 0).DiscretionaryAcl is null) return false;
            var rules = security.GetAccessRules(true, true, typeof(SecurityIdentifier)).Cast<FileSystemAccessRule>().ToArray();
            return rules is [var rule] && !rule.IsInherited && rule.IdentityReference == user &&
                rule.AccessControlType == AccessControlType.Allow && rule.FileSystemRights == FileSystemRights.FullControl &&
                rule.InheritanceFlags == (InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit) &&
                rule.PropagationFlags == PropagationFlags.None;
        }
    }
}
