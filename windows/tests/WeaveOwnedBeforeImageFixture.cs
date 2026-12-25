// Optional native evidence only. No writes to the registry or installation tree.
using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32.SafeHandles;

public static class WeaveOwnedBeforeImageFixture
{
    private const string AppKey = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\{C6EC73B9-A01E-493F-A9E3-BC1747C219F1}_is1";
    private const uint GenericRead = 0x80000000, ReadControl = 0x20000, AttrRead = 0x80;
    private const uint ShareRead = 1, ShareWrite = 2, OpenExisting = 3;
    private const uint ReparseOpen = 0x00200000, BackupSemantics = 0x02000000;
    private const uint Dir = 0x10, Reparse = 0x400;
    private const uint FileChange = 0x500d0156, AncestorChange = 0x100d0040, KeyChange = 0x500d0026;
    private const uint RegOpenLink = 8, RegQuery = 1, RegEnumerate = 8, RegWow64_64 = 0x0100;
    private const int MaxFile = 8 * 1024 * 1024, MaxValue = 8192;
    private static readonly string[] Measured = {"DisplayName","DisplayVersion","DisplayIcon","InstallLocation","EstimatedSize"};
    private static readonly string[] Files = {@"unins000.exe",@"unins000.dat",@"unins000.msg",@"setup\Weave.Setup.exe"};
    // Inno 6.7.1 built-in schema; presence is observed, not inferred from this allowlist.
    // Do not read the contents of user label, language, group or optional metadata.
    private static readonly HashSet<string> Strings = new HashSet<string>(StringComparer.Ordinal) {
        "DisplayName","DisplayVersion","DisplayIcon","InstallLocation","Publisher","UninstallString",
        "QuietUninstallString","InstallDate","Inno Setup: App Path","Inno Setup: Setup Version",
        "Inno Setup: Icon Group","Inno Setup: Language","Inno Setup: User"
    };
    private static readonly HashSet<string> Dwords = new HashSet<string>(StringComparer.Ordinal) {
        "EstimatedSize","NoModify","NoRepair","NoRemove","MajorVersion","MinorVersion",
        "VersionMajor","VersionMinor","Inno Setup: No Icons"
    };
    private static readonly SecurityIdentifier Installer = new SecurityIdentifier("S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464");

    // Call only from the same-repository hosted cross-version test, synchronously,
    // after the locked signed old example has installed and before the next installer.
    public static string Verify(string oldRelease)
    {
        Need(OperatingSystem.IsWindows() && Environment.Is64BitProcess &&
            Env("GITHUB_ACTIONS") == "true" && Env("RUNNER_ENVIRONMENT") == "github-hosted" &&
            Env("RUNNER_OS") == "Windows" && Env("GITHUB_EVENT_NAME") == "pull_request" &&
            Env("GITHUB_REPOSITORY") == "sundaysebasidian-byte/weave-client" &&
            Env("WEAVE_CROSS_VERSION_NATIVE_READBACK") == "1", "scope");
        Need(oldRelease != null && Regex.IsMatch(oldRelease, @"\A154fc8b3d77c5e90a38086839d907193a35607ad-[a-f0-9]{16}\z"), "old-release");
        string systemRoot = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
        string volume = Path.GetPathRoot(systemRoot);
        Need(volume != null && volume.Length == 3 && new DriveInfo(volume).DriveType == DriveType.Fixed &&
            string.Equals(new DriveInfo(volume).DriveFormat, "NTFS", StringComparison.OrdinalIgnoreCase) &&
            systemRoot == Path.GetFullPath(systemRoot) && systemRoot.Length > 3, "volume");
        string root = Path.Combine(systemRoot,"Weave");
        var held = new List<SafeFileHandle>();
        try
        {
            // Owned fixture install root and parents, held during every fixed file open.
            string cursor = volume;
            var drive = OpenDirectory(cursor, held, AncestorChange & ~0x10000u, BeforeImageAclRole.VolumeRoot);
            var volumeTag = Info(drive).Volume;
            foreach (string component in systemRoot.Substring(volume.Length).Split('\\'))
            {
                Need(component.Length != 0 && component != "." && component != ".." &&
                    !component.EndsWith(".") && !component.EndsWith(" "), "ancestor-name");
                cursor = Path.Combine(cursor,component);
                Need(Info(OpenDirectory(cursor,held,AncestorChange,BeforeImageAclRole.InstallAncestor)).Volume == volumeTag, "ancestor-volume");
            }
            Need(Info(OpenDirectory(root,held,FileChange,BeforeImageAclRole.OwnedAppDirectory)).Volume == volumeTag &&
                Info(OpenDirectory(Path.Combine(root,"setup"),held,FileChange,BeforeImageAclRole.OwnedSetupDirectory)).Volume == volumeTag, "owned-directory-volume");
            using (SafeRegistryHandle key = OpenFixedKey())
            {
                Protect(key,4,KeyChange,BeforeImageAclRole.FixedRegistration);
                var before = Census(key);
                var values = RawFive(key,before);
                Need(Decode(values[0]) == "Weave Windows 0.5.1" && Decode(values[1]) == "0.5.1" &&
                    Decode(values[2]) == Path.Combine(root,"versions",oldRelease,"Weave.Windows.exe") &&
                    Decode(values[3]) == root + @"\" &&
                    (values[4][0] | values[4][1] | values[4][2] | values[4][3]) != 0, "old-value-identity");
                var pinned = new SafeFileHandle[4];
                var facts = new FileInfoNative[4];
                var raw = new byte[4][];
                for (int i = 0; i < Files.Length; ++i)
                {
                    SafeFileHandle f = OpenBoundedFile(root,i);
                    if (f == null) continue; // Only proved FILE_NOT_FOUND at the single optional slot.
                    held.Add(f);
                    pinned[i] = f; facts[i] = Info(f);
                    ValidateOwnedFile(f,facts[i],volumeTag,i);
                    raw[i] = ReadBytes(f,facts[i]);
                }
                foreach (int i in new [] {0,1,3}) Need(pinned[i] != null, "missing-required-file");
                for (int i = 0; i < Files.Length; ++i)
                {
                    if (pinned[i] == null)
                    {
                        using (SafeFileHandle recheck = OpenBoundedFile(root,i))
                            Need(recheck == null, "optional-file-drift");
                        continue;
                    }
                    var reread = Info(pinned[i]);
                    ValidateOwnedFile(pinned[i],reread,volumeTag,i);
                    Need(SameFile(facts[i],reread) &&
                        CryptographicOperations.FixedTimeEquals(raw[i],ReadBytes(pinned[i],reread)), "file-readback");
                }
                var after = Census(key);
                Need(CensusEquals(before,after), "key-census-drift");
                var rereadValues = RawFive(key,after);
                for (int i = 0; i < Measured.Length; ++i)
                    Need(CryptographicOperations.FixedTimeEquals(values[i],rereadValues[i]), "value-readback");
                // The retained in-memory byte arrays never leave this function.
                // This is not durable backup, replay, production scope, or a restore proof.
                return "PASS scoped-native-before-image-readback";
            }
        }
        finally { for (int i = held.Count - 1; i >= 0; --i) held[i].Dispose(); }
    }

    private static string Env(string n) { return Environment.GetEnvironmentVariable(n); }
    private static void Need(bool ok, string fixedCode) { if (!ok) throw new InvalidDataException("before-image-" + fixedCode); }
    private static SafeRegistryHandle OpenFixedKey()
    {
        SafeRegistryHandle h;
        int rc = RegOpenKeyExW(new IntPtr(unchecked((int)0x80000002)),AppKey,RegOpenLink,ReadControl|RegWow64_64|RegQuery|RegEnumerate,out h);
        if (rc != 0 || h.IsInvalid) { if (h != null) h.Dispose(); Need(false,"key-open"); }
        return h;
    }
    private static Dictionary<string,(uint Kind,uint Bytes)> Census(SafeRegistryHandle key)
    {
        uint count, children;
        Need(RegQueryInfoKeyW(key,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,out children,IntPtr.Zero,
            IntPtr.Zero,out count,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero) == 0 &&
            children == 0 && count > 0 && count <= 48, "key-shape");
        var all = new Dictionary<string,(uint,uint)>(StringComparer.Ordinal);
        for (uint i = 0; i < count; ++i)
        {
            var name = new StringBuilder(128);
            uint len = (uint)name.Capacity, bytes = 0, kind;
            Need(RegEnumValueW(key,i,name,ref len,IntPtr.Zero,out kind,IntPtr.Zero,ref bytes) == 0,
                "key-enumeration");
            string n = name.ToString();
            Need(((kind == 1 && Strings.Contains(n) && bytes >= 2 && bytes <= MaxValue && bytes % 2 == 0) ||
                 (kind == 4 && Dwords.Contains(n) && bytes == 4)) && !all.ContainsKey(n),"unsupported-key-shape");
            all.Add(n,(kind,bytes));
        }
        var extra = new StringBuilder(128); uint extraLen = (uint)extra.Capacity, extraBytes = 0;
        Need(RegEnumValueW(key,count,extra,ref extraLen,IntPtr.Zero,out _,IntPtr.Zero,ref extraBytes) == 259,
            "key-enumeration-incomplete");
        return all;
    }
    private static bool CensusEquals(Dictionary<string,(uint Kind,uint Bytes)> a,
                                      Dictionary<string,(uint Kind,uint Bytes)> b)
    {
        if (a.Count != b.Count) return false;
        foreach (var f in a) if (!b.TryGetValue(f.Key,out var got) || f.Value != got) return false;
        return true;
    }
    private static byte[][] RawFive(SafeRegistryHandle key, Dictionary<string,(uint Kind,uint Bytes)> census)
    {
        var rows = new byte[Measured.Length][];
        for (int i = 0; i < Measured.Length; ++i)
        {
            Need(census.TryGetValue(Measured[i],out var f) && f.Kind == (i == 4 ? 4u : 1u), "value-kind");
            uint n = f.Bytes, kind;
            rows[i] = new byte[checked((int)n)];
            Need(RegQueryValueExW(key,Measured[i],IntPtr.Zero,out kind,rows[i],ref n) == 0 &&
                kind == f.Kind && n == f.Bytes, "value-read");
        }
        return rows;
    }
    private static string Decode(byte[] value)
    {
        string s;
        try { s = new UnicodeEncoding(false,false,true).GetString(value); }
        catch (DecoderFallbackException) { throw new InvalidDataException("before-image-value-encoding"); }
        Need(s.Length >= 2 && s.IndexOf('\0') == s.Length - 1, "value-terminator");
        return s.Substring(0,s.Length-1);
    }

    private static SafeFileHandle OpenDirectory(string path,List<SafeFileHandle> held,uint forbidden,BeforeImageAclRole role)
    {
        var h = CreateFileW(path,ReadControl|AttrRead,ShareRead|ShareWrite,IntPtr.Zero,OpenExisting,
                            ReparseOpen|BackupSemantics,IntPtr.Zero);
        held.Add(h);
        Need(!h.IsInvalid && (Info(h).Attributes & (Dir|Reparse)) == Dir, "directory-open");
        Protect(h,1,forbidden,role);
        return h;
    }
    private static SafeFileHandle OpenBoundedFile(string root,int slot)
    {
        Need(slot >= 0 && slot < Files.Length, "file-slot");
        var h = CreateFileW(Path.Combine(root,Files[slot]), GenericRead|ReadControl|AttrRead,
                            ShareRead,IntPtr.Zero,OpenExisting,ReparseOpen,IntPtr.Zero);
        if (!h.IsInvalid) return h;
        int err = Marshal.GetLastWin32Error();
        h.Dispose();
        Need(slot == 2 && err == 2,"file-open");
        return null;
    }
    private static FileInfoNative Info(SafeFileHandle h)
    {
        Need(GetFileInformationByHandle(h,out var x),"file-info");
        return x;
    }
    private static void ValidateOwnedFile(SafeFileHandle h, FileInfoNative f, uint volume,int slot)
    {
        Need((f.Attributes & (Dir|Reparse)) == 0 && f.Links == 1 && f.Volume == volume &&
            (f.IndexHigh != 0 || f.IndexLow != 0) && f.SizeHigh == 0 && f.SizeLow > 0 &&
            f.SizeLow <= MaxFile,"file-shape");
        Protect(h,1,FileChange,BeforeImageAclDiscriminator.FileRole(slot));
    }
    private static bool SameFile(FileInfoNative a,FileInfoNative b)
    {
        return a.Volume == b.Volume && a.IndexHigh == b.IndexHigh && a.IndexLow == b.IndexLow &&
               a.SizeHigh == b.SizeHigh && a.SizeLow == b.SizeLow && a.LastWrite.Equals(b.LastWrite) &&
               a.Created.Equals(b.Created);
    }
    private static byte[] ReadBytes(SafeFileHandle h,FileInfoNative f)
    {
        var b = new byte[checked((int)f.SizeLow)];
        int done = 0;
        while (done < b.Length)
        {
            int n = RandomAccess.Read(h,b.AsSpan(done),done);
            Need(n > 0,"file-read");
            done += n;
        }
        return b;
    }
    private static bool Trusted(SecurityIdentifier sid)
    {
        return sid != null && (sid.IsWellKnown(WellKnownSidType.LocalSystemSid) ||
              sid.IsWellKnown(WellKnownSidType.BuiltinAdministratorsSid) || sid.Equals(Installer));
    }
    private static void Protect(SafeHandle handle,int objectType,uint forbidden,BeforeImageAclRole role)
    {
        IntPtr sd, owner, group, dacl, sacl;
        Need(GetSecurityInfo(handle,objectType,5,out owner,out group,out dacl,out sacl,out sd) == 0 &&
            sd != IntPtr.Zero,"acl-handle");
        try
        {
            int n = checked((int)GetSecurityDescriptorLength(sd));
            Need(n >= 20 && n <= 65536,"acl-length");
            var b = new byte[n]; Marshal.Copy(sd,b,0,n);
            var actual = new RawSecurityDescriptor(b,0);
            Need(Trusted(actual.Owner) && actual.DiscretionaryAcl != null,"acl-owner");
            foreach (GenericAce a in actual.DiscretionaryAcl)
            {
                if ((a.AceFlags & AceFlags.InheritOnly) != 0) continue;
                var ace = a as CommonAce;
                Need(ace != null && (ace.AceQualifier == AceQualifier.AccessAllowed ||
                    ace.AceQualifier == AceQualifier.AccessDenied),"unsupported-acl");
                if (ace.AceQualifier == AceQualifier.AccessAllowed &&
                    !Trusted(ace.SecurityIdentifier) && (unchecked((uint)ace.AccessMask)&forbidden) != 0)
                    Need(false,BeforeImageAclDiscriminator.Reject(role,(a.AceFlags & AceFlags.Inherited) != 0,
                        unchecked((uint)ace.AccessMask)&forbidden));
            }
        }
        finally { LocalFree(sd); }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FileInfoNative {
        public uint Attributes;
        public System.Runtime.InteropServices.ComTypes.FILETIME Created, LastAccess, LastWrite;
        public uint Volume, SizeHigh, SizeLow, Links, IndexHigh, IndexLow;
    }
    [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
    private static extern SafeFileHandle CreateFileW(string name,uint access,uint sharing,IntPtr security,uint disp,uint flags,IntPtr template);
    [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetFileInformationByHandle(SafeFileHandle h,out FileInfoNative info);
    [DllImport("kernel32.dll",ExactSpelling=true)]
    private static extern IntPtr LocalFree(IntPtr value);
    [DllImport("advapi32.dll",ExactSpelling=true)]
    private static extern uint GetSecurityDescriptorLength(IntPtr value);
    [DllImport("advapi32.dll",ExactSpelling=true)]
    private static extern uint GetSecurityInfo(SafeHandle handle,int type,uint security,out IntPtr owner,out IntPtr group,
        out IntPtr dacl,out IntPtr sacl,out IntPtr descriptor);
    [DllImport("advapi32.dll",ExactSpelling=true,CharSet=CharSet.Unicode)]
    private static extern int RegOpenKeyExW(IntPtr key,string subkey,uint options,uint access,out SafeRegistryHandle result);
    [DllImport("advapi32.dll",ExactSpelling=true,CharSet=CharSet.Unicode)]
    private static extern int RegQueryInfoKeyW(SafeRegistryHandle key,IntPtr @class,IntPtr classLength,IntPtr reserved,
        out uint subkeys,IntPtr maxSubkeyLen,IntPtr maxClassLen,out uint values,IntPtr maxValueNameLen,IntPtr maxValue,
        IntPtr securityLen,IntPtr lastWrite);
    [DllImport("advapi32.dll",ExactSpelling=true,CharSet=CharSet.Unicode)]
    private static extern int RegEnumValueW(SafeRegistryHandle key,uint index,StringBuilder name,ref uint nameChars,
        IntPtr reserved,out uint type,IntPtr data,ref uint dataLen);
    [DllImport("advapi32.dll",ExactSpelling=true,CharSet=CharSet.Unicode)]
    private static extern int RegQueryValueExW(SafeRegistryHandle key,string name,IntPtr reserved,out uint type,
        [Out] byte[] data,ref uint dataLen);
}

internal enum BeforeImageAclRole
{
    VolumeRoot, InstallAncestor, OwnedAppDirectory, OwnedSetupDirectory, FixedRegistration,
    UninstallerProgram, UninstallerData, OptionalUninstallerMessages, SetupHelper
}

// Never format an identity, ACL record, complete ACE mask, path, or application data.
// Only the already-rejected overlap is passed from the unchanged fail-closed predicate.
internal static class BeforeImageAclDiscriminator
{
    internal static BeforeImageAclRole FileRole(int slot)
    {
        switch (slot)
        {
            case 0: return BeforeImageAclRole.UninstallerProgram;
            case 1: return BeforeImageAclRole.UninstallerData;
            case 2: return BeforeImageAclRole.OptionalUninstallerMessages;
            case 3: return BeforeImageAclRole.SetupHelper;
            default: return (BeforeImageAclRole)(-1);
        }
    }

    internal static string Reject(BeforeImageAclRole role,bool inherited,uint overlap)
    {
        string label;
        switch (role)
        {
            case BeforeImageAclRole.VolumeRoot: label = "volume-root"; break;
            case BeforeImageAclRole.InstallAncestor: label = "install-ancestor"; break;
            case BeforeImageAclRole.OwnedAppDirectory: label = "owned-app-dir"; break;
            case BeforeImageAclRole.OwnedSetupDirectory: label = "owned-setup-dir"; break;
            case BeforeImageAclRole.FixedRegistration: label = "fixed-registration"; break;
            case BeforeImageAclRole.UninstallerProgram: label = "uninstaller-program"; break;
            case BeforeImageAclRole.UninstallerData: label = "uninstaller-data"; break;
            case BeforeImageAclRole.OptionalUninstallerMessages: label = "optional-messages"; break;
            case BeforeImageAclRole.SetupHelper: label = "setup-helper"; break;
            default: label = "unknown-role"; break;
        }
        return "untrusted-writer-" + label + (inherited ? "-allow-inherited-" : "-allow-explicit-") +
            "overlap-" + overlap.ToString("x8",System.Globalization.CultureInfo.InvariantCulture);
    }
}
