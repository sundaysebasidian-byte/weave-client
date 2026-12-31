using Weave.Windows.Core;
using System.ComponentModel;
using System.Runtime.InteropServices;

namespace Weave.Windows;

/// <summary>Classic desktop dialog also works when the TUN app is elevated.</summary>
internal static class DesktopFilePicker
{
    internal static string? Open(IntPtr owner, string? filter = null) =>
        Pick(owner, filter ?? L.T("订阅配置或 Weave 导出包\0*.yaml;*.yml;*.json;*.txt;*.zip;*.weavebackup\0\0"), false, "");
    internal static string? SaveZip(IntPtr owner) => Pick(owner, L.T("ZIP 配置包\0*.zip\0\0"), true, "Weave-subscriptions.zip", "zip");
    internal static string? OpenBackup(IntPtr owner) => Pick(owner, L.T("Weave 加密备份\0*.weavebackup\0\0"), false, "");
    internal static string? SaveBackup(IntPtr owner) => Pick(owner, L.T("Weave 加密备份\0*.weavebackup\0\0"), true, "Weave.weavebackup", "weavebackup");
    internal static string? SaveDiagnosticText(IntPtr owner) =>
        Pick(owner, L.T("脱敏检测文本\0*.txt\0\0"), true, "Weave-diagnostics.txt", "txt", promptOverwrite: false);
    // The existing isolated UI self-test checks the actual SDK layout without opening a dialog.
    internal static void CheckNativeLayout()
    {
        if (Marshal.SizeOf<OpenFileName>() != (IntPtr.Size == 8 ? 152 : 88) ||
            Marshal.OffsetOf<OpenFileName>(nameof(OpenFileName.File)).ToInt32() != (IntPtr.Size == 8 ? 48 : 28))
            throw new InvalidOperationException("Unexpected OPENFILENAMEW size or output-buffer offset.");
    }

    private static string? Pick(IntPtr owner, string filter, bool save, string initialName,
        string? defaultExtension = null, bool promptOverwrite = true)
    {
        // OPENFILENAMEW requires a caller-owned, writable WCHAR buffer, not a
        // managed StringBuilder embedded in the native structure. Keep both the
        // output and double-NUL filter alive until the synchronous dialog returns.
        var file = new char[32768];
        initialName.CopyTo(0, file, 0, initialName.Length);
        var filterChars = filter.TrimEnd('\0').Concat(new[] { '\0', '\0' }).ToArray();
        var filePin = GCHandle.Alloc(file, GCHandleType.Pinned);
        try
        {
            var filterPin = GCHandle.Alloc(filterChars, GCHandleType.Pinned);
            try
            {
                var data = new OpenFileName
                {
                    Size = Marshal.SizeOf<OpenFileName>(), Owner = owner, Filter = filterPin.AddrOfPinnedObject(), FilterIndex = 1,
                    File = filePin.AddrOfPinnedObject(), MaxFile = file.Length,
                    // Explorer, path must exist, leave current directory alone, no Recent list entry.
                    // For the new-only report picker, OFN_NOTESTFILECREATE prevents the dialog
                    // from creating the selected destination before our verified commit.
                    Flags = 0x00080000 | 0x00000800 | 0x00000008 | 0x02000000 |
                        (save ? (promptOverwrite ? 0x2 : 0x00010000) : 0x1000),
                    DefaultExtension = defaultExtension,
                };
                if (!(save ? GetSaveFileNameW(ref data) : GetOpenFileNameW(ref data)))
                {
                    var error = CommDlgExtendedError();
                    if (error != 0) throw new Win32Exception((int)error, L.T("无法打开文件选择窗口"));
                    return null;
                }
                var end = Array.IndexOf(file, '\0');
                if (end <= 0) throw new InvalidDataException(L.T("无法读取所选文件路径"));
                return new string(file, 0, end);
            }
            finally { filterPin.Free(); }
        }
        finally { filePin.Free(); }
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct OpenFileName
    {
        public int Size;
        public IntPtr Owner, Instance;
        public IntPtr Filter;
        public IntPtr CustomFilter;
        public int MaxCustomFilter, FilterIndex;
        public IntPtr File;
        public int MaxFile;
        public IntPtr FileTitle;
        public int MaxFileTitle;
        public string? InitialDirectory, Title;
        public int Flags;
        public short FileOffset, FileExtension;
        public string? DefaultExtension;
        public IntPtr CustomData, Hook, TemplateName, Reserved;
        public int ReservedValue, FlagsEx;
    }
    [DllImport("comdlg32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetOpenFileNameW(ref OpenFileName data);
    [DllImport("comdlg32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetSaveFileNameW(ref OpenFileName data);
    [DllImport("comdlg32.dll")]
    private static extern uint CommDlgExtendedError();
}
