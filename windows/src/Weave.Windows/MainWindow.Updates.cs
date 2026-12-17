using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private enum ManualUpdateCheck { None, Checking, UnsupportedArchitecture, DisabledBuild, Current, Available, Incomplete }
    private ManualUpdateCheck _manualUpdateCheck;
    private Version? _manualAvailableVersion;

    private bool _updateInFlight;
    private bool _updatePreferenceReady;
    private CancellationTokenSource? _automaticFeedCheck;
    private readonly WindowsUpdatePreference _updatePreference =
        new(Path.Combine(AppPaths.DataRoot,"windows-update-preference"),TimeProvider.System);
    private Version? _lastOffered;
    private static readonly HttpClient UpdateHttp = WindowsUpdate.CreateHttpClient();
    private static readonly string UpdateCache = Path.Combine(AppPaths.DataRoot, "windows-updates");
    private string UpdateText(string zh, string en) => L.Language == "en" ? en : zh;
    private void SetManualUpdateCheck(bool manual, ManualUpdateCheck status, Version? availableVersion = null)
    {
        if (!manual || !_initialized || _closed || _shuttingDown) return;
        _manualUpdateCheck = status;
        _manualAvailableVersion = status == ManualUpdateCheck.Available ? availableVersion : null;
        RefreshManualUpdateCheckText();
    }

    private void CompleteManualUpdateCheck(bool manual)
    {
        if (_manualUpdateCheck == ManualUpdateCheck.Checking)
            SetManualUpdateCheck(manual, ManualUpdateCheck.Incomplete);
    }

    private void RefreshManualUpdateCheckText()
    {
        if (!_initialized || _closed || _shuttingDown) return;
        var text = _manualUpdateCheck switch
        {
            ManualUpdateCheck.None => "",
            ManualUpdateCheck.Checking => L.T("正在检查更新…"),
            ManualUpdateCheck.UnsupportedArchitecture => L.T("这台设备的架构暂不支持此更新检查。"),
            ManualUpdateCheck.DisabledBuild => L.T("此构建未启用更新检查。"),
            ManualUpdateCheck.Current => L.T("上次手动检查：已是最新版本。"),
            ManualUpdateCheck.Available when _manualAvailableVersion is { } version =>
                L.F($"上次手动检查：发现可用版本 v{version.ToString(version.Build < 0 ? 2 : 3)}。"),
            _ => L.T("上次手动检查未完成。"),
        };
        ManualWindowsUpdateStatusText.Text = text;
        ManualWindowsUpdateStatusText.Visibility = text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    private async void WindowsUpdate_Click(object sender, RoutedEventArgs e) => await CheckWindowsUpdatesAsync(manual:true);

    private void AutomaticWindowsUpdates_Toggled(object sender, RoutedEventArgs e)
    {
        if (!_updatePreferenceReady || sender is not ToggleSwitch toggle || toggle.IsOn == _updatePreference.Enabled) return;
        try { _updatePreference.SetEnabled(toggle.IsOn); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            toggle.IsOn = _updatePreference.Enabled;
            Toast(L.T("无法保存更新偏好"),MessageKind.Warning);
            return;
        }
        if (!toggle.IsOn) _automaticFeedCheck?.Cancel();
    }

    private async void ForegroundUpdateActivated(object sender, WindowActivatedEventArgs args)
    {
        if (args.WindowActivationState != WindowActivationState.Deactivated)
            await CheckWindowsUpdatesAsync(manual:false);
    }

    internal async Task WatchWindowsUpdatesAsync()
    {
        AutomaticWindowsUpdates.IsOn = _updatePreference.Enabled;
        _updatePreferenceReady = true;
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
            Activated += ForegroundUpdateActivated;
            while (!ct.IsCancellationRequested)
            {
                await CheckWindowsUpdatesAsync(manual:false);
                await Task.Delay(WindowsUpdatePreference.Interval, ct);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { }
        finally { Activated -= ForegroundUpdateActivated; }
    }

    internal async Task CheckWindowsUpdatesAsync(bool manual)
    {
        if (_closed || _shuttingDown || _updateInFlight ||
            (!manual && (!_updatePreference.CanProbeAutomatically || _hiddenToTray || IsMinimized()))) return;
        _updateInFlight = true;
        ManualWindowsUpdateButton.IsEnabled = false;
        string? directory = null;
        bool installerStillRunning = false;
        var lifetime = _lifetime.Token;
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(lifetime);
        try
        {
            SetManualUpdateCheck(manual, ManualUpdateCheck.Checking);
            if (RuntimeInformation.ProcessArchitecture != Architecture.X64) { SetManualUpdateCheck(manual, ManualUpdateCheck.UnsupportedArchitecture); if (manual) Toast(UpdateText("当前架构暂无更新","No updates for this architecture")); return; }
            var assembly = typeof(MainWindow).Assembly;
            using var key = assembly.GetManifestResourceStream("Weave.Windows.UpdateKey");
            if (key is null) { SetManualUpdateCheck(manual, ManualUpdateCheck.DisabledBuild); if (manual) Toast(UpdateText("此构建未启用自动更新","Updates are not enabled in this build")); return; }
            using var bytes = new MemoryStream();
            key.CopyTo(bytes);
            deadline.CancelAfter(TimeSpan.FromSeconds(20));
            if (!manual) _automaticFeedCheck = deadline;
            byte[] feed;
            try
            {
                if (!await Task.Run(() => _updatePreference.ReserveProbe(manual), deadline.Token)) return;
                deadline.Token.ThrowIfCancellationRequested();
                feed = await WindowsUpdate.ReadFeedAsync(UpdateHttp,deadline.Token);
            }
            finally { _automaticFeedCheck = null; }
            deadline.Token.ThrowIfCancellationRequested();
            var update = WindowsUpdate.Read(feed,bytes.ToArray());
            if (!update.IsNewerThan(assembly.GetName().Version!)) { SetManualUpdateCheck(manual, ManualUpdateCheck.Current); if (manual) Toast(UpdateText("已是最新版本","You're up to date")); return; }
            SetManualUpdateCheck(manual, ManualUpdateCheck.Available, update.Version);
            if (!manual && (_lastOffered == update.Version || !_updatePreference.Enabled || _hiddenToTray || IsMinimized())) return;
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
                await using var hold = await StageWindowsUpdateAsync(update,path,deadline.Token);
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
        catch (UpdateDownloadCanceledException)
        { if (!_closed) Toast(L.T("已取消下载")); }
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
            if (!_closed) ManualWindowsUpdateButton.IsEnabled = true;
            CompleteManualUpdateCheck(manual);
        }
    }

    private async Task<FileStream> StageWindowsUpdateAsync(WindowsUpdate update,string path,CancellationToken ct)
    {
        using var download = CancellationTokenSource.CreateLinkedTokenSource(ct);
        bool finish = false, closing = false;
        var bar = new ProgressBar { Minimum = 0, Maximum = 100, IsIndeterminate = true };
        var dialog = new ContentDialog
        {
            XamlRoot = RootGrid.XamlRoot,
            Title = L.T("正在下载安装包"),
            Content = bar,
            CloseButtonText = L.T("取消下载")
        };
        dialog.Closing += (_, _) =>
        {
            closing = true;
            if (!finish) download.Cancel();
        };
        var presentation = dialog.ShowAsync();
        var progress = new Progress<int>(percent =>
        {
            if (finish || bar.Value >= percent) return;
            bar.IsIndeterminate = false;
            bar.Value = percent;
        });
        FileStream? verified = null;
        try
        {
            await update.StageAsync(UpdateHttp,path,download.Token,progress);
            dialog.Title = L.T("正在验证安装包");
            bar.Value = 100;
            bar.IsIndeterminate = true;
            verified = await update.AcquireVerifiedAsync(path,download.Token);
            download.Token.ThrowIfCancellationRequested();
        }
        catch (OperationCanceledException)
        {
            if (verified is not null) await verified.DisposeAsync();
            verified = null;
            if (!ct.IsCancellationRequested && download.IsCancellationRequested) throw new UpdateDownloadCanceledException();
            throw;
        }
        finally
        {
            // Callbacks are on the XAML thread; wait for the modal to close before handing off to the installer.
            finish = true;
            try { if (!closing) dialog.Hide(); await presentation; }
            catch { if (verified is not null) await verified.DisposeAsync(); throw; }
        }
        return verified ?? throw new IOException("Update verification did not produce an installer.");
    }

    private sealed class UpdateDownloadCanceledException : OperationCanceledException { }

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
