using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _updateInFlight;
    private Version? _lastOffered;
    private static readonly HttpClient UpdateHttp = WindowsUpdate.CreateHttpClient();
    private static readonly string UpdateCache = Path.Combine(AppPaths.DataRoot, "windows-updates");
    private string UpdateText(string zh, string en) => L.Language == "en" ? en : zh;
    private async void WindowsUpdate_Click(object sender, RoutedEventArgs e) => await CheckWindowsUpdatesAsync(manual:true);

    internal async Task WatchWindowsUpdatesAsync()
    {
        // UI acceptance uses isolated profiles; never contact the real feed in preview/tests.
        if (!string.IsNullOrEmpty(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT"))) return;
        var ct = _lifetime.Token;
        try
        {
            // Following a committed interactive update, keep this run eligible to clean its staged installer
            // after Setup has dropped its handle. A regular launch preserves recent in-progress installers.
            bool restarted = Environment.GetCommandLineArgs().Contains("--weave-after-update",StringComparer.Ordinal);
            await Task.Delay(TimeSpan.FromSeconds(20), ct);
            RemoveOldUpdateDownloads(restarted ? TimeSpan.Zero : TimeSpan.FromDays(1));
            while (!ct.IsCancellationRequested)
            {
                await CheckWindowsUpdatesAsync(manual:false);
                await Task.Delay(TimeSpan.FromHours(12), ct);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
    }

    internal async Task CheckWindowsUpdatesAsync(bool manual)
    {
        if (_closed || _shuttingDown || _updateInFlight || (!manual && (_hiddenToTray || _minimized))) return;
        _updateInFlight = true;
        string? directory = null;
        bool installerStillRunning = false;
        var lifetime = _lifetime.Token;
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(lifetime);
        try
        {
            if (RuntimeInformation.ProcessArchitecture != Architecture.X64) { if (manual) Toast(UpdateText("当前架构暂无更新","No updates for this architecture")); return; }
            var assembly = typeof(MainWindow).Assembly;
            using var key = assembly.GetManifestResourceStream("Weave.Windows.UpdateKey");
            if (key is null) { if (manual) Toast(UpdateText("此构建未启用自动更新","Updates are not enabled in this build")); return; }
            using var bytes = new MemoryStream();
            key.CopyTo(bytes);
            deadline.CancelAfter(TimeSpan.FromSeconds(20));
            var update = WindowsUpdate.Read(await WindowsUpdate.ReadFeedAsync(UpdateHttp,deadline.Token),bytes.ToArray());
            if (!update.IsNewerThan(assembly.GetName().Version!)) { if (manual) Toast(UpdateText("已是最新版本","You're up to date")); return; }
            if (!manual && (_lastOffered == update.Version || _hiddenToTray || _minimized)) return;
            if (_closed || _shuttingDown || lifetime.IsCancellationRequested || RootGrid.XamlRoot is null) return;
            deadline.CancelAfter(Timeout.InfiniteTimeSpan);
            var confirm = new ContentDialog
            {
                XamlRoot = RootGrid.XamlRoot,
                Title = UpdateText("发现新版本 ","Update available: ") + update.Version,
                PrimaryButtonText = UpdateText("下载并安装","Download and install"),
                CloseButtonText = UpdateText("稍后","Later"),
                DefaultButton = ContentDialogButton.Close
            };
            var result = await confirm.ShowAsync();
            _lastOffered = update.Version;
            if (result != ContentDialogResult.Primary || _closed || _shuttingDown) return;
            deadline.CancelAfter(TimeSpan.FromMinutes(10));
            directory = Path.Combine(UpdateCache,Guid.NewGuid().ToString("N"));
            Process process;
            using (UpdateFiles.PinDirectories(directory,create:true))
            {
                var path = Path.Combine(directory,"Weave-Setup.exe");
                Toast(UpdateText("正在下载安装包…","Downloading installer…"));
                await update.StageAsync(UpdateHttp,path,deadline.Token);
                await using var hold = await update.AcquireVerifiedAsync(path,deadline.Token);
                deadline.Token.ThrowIfCancellationRequested();
                process = Process.Start(new ProcessStartInfo(path, "/WEAVEUPDATE") { UseShellExecute = true, WorkingDirectory = Environment.SystemDirectory })
                    ?? throw new IOException("No installer process.");
            }
            // A confirmed update may close this app. If it remains alive (cancel/failure), clean the staging file
            // after the interactive installer exits. If shutdown interrupts this wait, the restarted app sweeps it.
            installerStillRunning = true;
            using (process) await process.WaitForExitAsync(lifetime);
            installerStillRunning = false;
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (System.ComponentModel.Win32Exception e) when (e.NativeErrorCode == 1223)
        { if (!_closed) Toast(UpdateText("已取消安装","Installation canceled")); }
        catch (Exception)
        {
            // Background outages are silent; a click always gets actionable feedback without sensitive details.
            if (manual || directory is not null) if (!_closed) Toast(UpdateText("更新未完成，请稍后重试","Update not completed. Try again later."),MessageKind.Warning);
        }
        finally
        {
            if (directory is not null && !installerStillRunning) RemoveUpdateDownload(directory);
            _updateInFlight = false;
        }
    }

    private static void RemoveOldUpdateDownloads(TimeSpan retention)
    {
        try
        {
            using var pinned = UpdateFiles.PinDirectories(UpdateCache);
            var cutoff = DateTime.UtcNow - retention;
            foreach (string dir in Directory.EnumerateDirectories(UpdateCache))
                if (Guid.TryParseExact(Path.GetFileName(dir),"N",out _) && Directory.GetLastWriteTimeUtc(dir) < cutoff) RemoveUpdateDownload(dir);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }
    private static void RemoveUpdateDownload(string dir)
    {
        try
        {
            using var parent = UpdateFiles.PinDirectories(UpdateCache);
            using (UpdateFiles.PinDirectories(dir)) File.Delete(Path.Combine(dir,"Weave-Setup.exe"));
            Directory.Delete(dir,false);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }
}
