using System.ComponentModel;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Weave.Windows.Core;

/// <summary>Never follow a Windows reparse point while opening an update path. Keep directory entries stable through launch.</summary>
internal static class UpdateFiles
{
    const uint ReadData = 0x80000000, ReadAttributes = 0x80, ShareRead = 1, OpenExisting = 3;
    const uint OpenReparsePoint = 0x00200000, BackupSemantics = 0x02000000, Overlapped = 0x40000000;

    public static FileStream OpenForVerification(string path)
    {
        if (!OperatingSystem.IsWindows()) return new(path,FileMode.Open,FileAccess.Read,FileShare.Read,65536,true);
        var handle = Open(path, directory:false);
        try { return new FileStream(handle,FileAccess.Read,65536,isAsync:true); }
        catch { handle.Dispose(); throw; }
    }

    // Build and pin each directory individually: the immutable parent prevents path redirection during child creation.
    public static IDisposable PinDirectories(string path, bool create = false)
    {
        var handles = new List<SafeFileHandle>();
        try
        {
            if (OperatingSystem.IsWindows())
            {
                var full = Path.GetFullPath(path);
                var root = Path.GetPathRoot(full)!;
                if (root.Length != 3 || root[1] != ':') throw new IOException("Update staging requires a local drive.");
                handles.Add(Open(root,directory:true));
                var next = root;
                foreach (var part in full[root.Length..].Split(Path.DirectorySeparatorChar,StringSplitOptions.RemoveEmptyEntries))
                {
                    next = Path.Combine(next,part);
                    if (create) Directory.CreateDirectory(next);
                    handles.Add(Open(next,directory:true));
                }
            }
            else if (create) Directory.CreateDirectory(path);
            return new Pinned(handles);
        }
        catch { foreach (var handle in handles) handle.Dispose(); throw; }
    }

    static SafeFileHandle Open(string path, bool directory)
    {
        var handle = CreateFile(path,directory ? ReadAttributes : ReadData,ShareRead,IntPtr.Zero,OpenExisting,
            OpenReparsePoint | (directory ? BackupSemantics : Overlapped),IntPtr.Zero);
        try
        {
            if (handle.IsInvalid || !GetFileInformationByHandleEx(handle,9,out var info,8))
                throw new IOException("Cannot safely open update staging.", new Win32Exception(Marshal.GetLastWin32Error()));
            var attrs = (FileAttributes)info.Attributes;
            if (attrs.HasFlag(FileAttributes.ReparsePoint) || attrs.HasFlag(FileAttributes.Directory) != directory)
                throw new IOException("Update staging must use ordinary files and directories.");
            return handle;
        }
        catch { handle.Dispose(); throw; }
    }

    private readonly struct Pinned(List<SafeFileHandle> handles) : IDisposable
    {
        public void Dispose()
        {
            for (var i=handles.Count-1; i>=0; --i) handles[i].Dispose();
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    struct AttributeTag { public uint Attributes, Tag; }

    [DllImport("kernel32.dll", EntryPoint="CreateFileW", CharSet=CharSet.Unicode, ExactSpelling=true, SetLastError=true)]
    static extern SafeFileHandle CreateFile(string path,uint access,uint sharing,IntPtr security,uint disposition,uint flags,IntPtr template);
    [DllImport("kernel32.dll", ExactSpelling=true, SetLastError=true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    static extern bool GetFileInformationByHandleEx(SafeFileHandle handle,int kind,out AttributeTag info,uint size);
}
