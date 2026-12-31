using Microsoft.UI.Xaml;

namespace Weave.Windows;

public partial class App : Application
{
    private FileStream? _instanceLock;
    public static MainWindow? MainWindow { get; private set; }

    public App()
    {
        UnhandledException += (_, args) => RecordStartupFailure(new Exception(args.Message, args.Exception));
        try { InitializeComponent(); }
        catch (Exception error) { RecordStartupFailure(error); throw; }
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            var directory = AppPaths.DataRoot;
            Directory.CreateDirectory(directory);
            var lockPath = Path.Combine(directory, "desktop-instance.lock");
            _instanceLock = TryAcquireInstanceLock(lockPath);
            if (_instanceLock is null)
            {
                using var current = System.Diagnostics.Process.GetCurrentProcess();
                var delivered = false;
                foreach (var process in System.Diagnostics.Process.GetProcessesByName(current.ProcessName))
                {
                    using (process)
                    {
                        try
                        {
                            if (process.Id == current.Id || process.SessionId != current.SessionId) continue;
                            if (WindowActivation.TryShow(process.Id)) { delivered = true; break; }
                        }
                        catch (Exception error) when (error is InvalidOperationException or System.ComponentModel.Win32Exception)
                        { /* Another instance may exit while its window is being found. */ }
                    }
                }
                // A previous owner may have exited before its matching window
                // was found. One new exclusive open can recover that race; no
                // polling or second window while another owner still holds it.
                if (!delivered) _instanceLock = TryAcquireInstanceLock(lockPath);
                if (_instanceLock is null) { Exit(); return; }
            }
            AppDomain.CurrentDomain.ProcessExit += (_, _) => _instanceLock?.Dispose();
            MainWindow = new MainWindow();
            if (!Environment.GetCommandLineArgs().Contains(Core.SignInStart.Argument, StringComparer.Ordinal) || !MainWindow.StartInTray())
                MainWindow.Activate();
            _ = MainWindow.WatchWindowsUpdatesAsync();
        }
        catch (Exception error) { RecordStartupFailure(error); throw; }
    }

    private static FileStream? TryAcquireInstanceLock(string path)
    {
        try { return new FileStream(path, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None); }
        catch (IOException error) when (error.HResult == unchecked((int)0x80070020))
        { return null; } // Windows ERROR_SHARING_VIOLATION only; disk/access failures are real startup errors.
    }

    internal static void RecordStartupFailure(Exception error)
    {
        // Opt-in build diagnostic only; normal users do not create a crash report.
        var path = Environment.GetEnvironmentVariable("WEAVE_STARTUP_DIAGNOSTIC");
        if (!string.IsNullOrEmpty(path)) File.AppendAllText(path, error + Environment.NewLine);
    }
}
