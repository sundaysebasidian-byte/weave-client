using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _updateInFlight;
    private PendingUpdateInstaller? _pendingUpdateInstaller;
    private UpdateInstallerHandoff<Process>? _activeUpdateInstaller;
    private sealed record PendingUpdateInstaller(UpdateInstallerHandoff<Process> Handoff, string Directory);
    private bool _installerInspectionRequested;
    private string? _lastExactInstallerExit;
    private bool _updatePreferenceReady;
    private CancellationTokenSource? _automaticFeedCheck;
    private readonly WindowsUpdatePreference _updatePreference =
        new(Path.Combine(AppPaths.DataRoot,"windows-update-preference"),TimeProvider.System);
    private Version? _lastOffered;
    private static readonly HttpClient UpdateHttp = WindowsUpdate.CreateHttpClient();
    private static readonly string UpdateCache = Path.Combine(AppPaths.DataRoot, "windows-updates");
    private string UpdateText(string zh, string en) => L.Language == "en" ? en : zh;
    private async void WindowsUpdate_Click(object sender, RoutedEventArgs e) => await CheckWindowsUpdatesAsync(manual:true);

    private void InspectWindowsInstaller_Click(object sender, RoutedEventArgs e)
        => RefreshWindowsInstallerStatus(userRequested: true);

    // Observation only: no feed, wait, process launch, stage cleanup or lock acquisition.
    private void RefreshWindowsInstallerStatus(bool userRequested = false)
    {
        if (_closed || _shuttingDown) return;
        _installerInspectionRequested |= userRequested;
        var owner = _activeUpdateInstaller ?? _pendingUpdateInstaller?.Handoff;
        var state = owner?.InspectProcess(WindowsInstallActivity.ReadProcess);
        var maintenance = WindowsInstallActivity.ReadMaintenance();
        WindowsInstallerStatusText.Text = L.T(UpdateInstallerInspection.FeedbackKey(state, maintenance, _lastExactInstallerExit));
        WindowsInstallerStatusText.Visibility = owner is not null || maintenance != MachineMaintenanceState.Idle ||
            _installerInspectionRequested || _lastExactInstallerExit is not null ? Visibility.Visible : Visibility.Collapsed;
    }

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
        {
            RefreshWindowsInstallerStatus();
            await CheckWindowsUpdatesAsync(manual:false);
        }
    }

    internal async Task WatchWindowsUpdatesAsync()
    {
        AutomaticWindowsUpdates.IsOn = _updatePreference.Enabled;
        _updatePreferenceReady = true;
        RefreshWindowsInstallerStatus();
        // UI acceptance uses isolated profiles; never contact the real feed in preview/tests.
        if (!string.IsNullOrEmpty(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT"))) return;
        var ct = _lifetime.Token;
        try
        {
            // Following a committed interactive update, keep this run eligible to clean its staged installer
            // after Setup has dropped its handle. A regular launch preserves recent in-progress installers.
            bool restarted = Environment.GetCommandLineArgs().Contains("--weave-after-update",StringComparer.Ordinal);
            await Task.Delay(TimeSpan.FromSeconds(20), ct);
            // A manual check may already have launched an installer during
            // this startup delay. Never sweep an in-flight/unconfirmed stage.
            if (!_updateInFlight && _pendingUpdateInstaller is null &&
                WindowsInstallActivity.ReadMaintenance() == MachineMaintenanceState.Idle)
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
        if (_closed || _shuttingDown || _updateInFlight) return;
        if (!manual && (!_updatePreference.CanProbeAutomatically || _hiddenToTray || IsMinimized())) return;
        if (!InstallerAvailable(manual)) return;
        _updateInFlight = true;
        ManualWindowsUpdateButton.IsEnabled = false;
        string? directory = null;
        var installer = new UpdateInstallerHandoff<Process>();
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
            if (!update.IsNewerThan(assembly.GetName().Version!)) { if (manual) Toast(UpdateText("已是最新版本","You're up to date")); return; }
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
            using (UpdateFiles.PinDirectories(directory,create:true))
            {
                var path = Path.Combine(directory,"Weave-Setup.exe");
                await using var hold = await StageWindowsUpdateAsync(update,path,deadline.Token);
                deadline.Token.ThrowIfCancellationRequested();
                // A different installer may have started while we downloaded.
                if (!InstallerAvailable(notify: true)) return;
                // Acquire the exact process before either verified staging lease can dispose.
                _lastExactInstallerExit = null;
                installer.Launch(() => Process.Start(new ProcessStartInfo(path, "/WEAVEUPDATE")
                    { UseShellExecute = true, WorkingDirectory = Environment.SystemDirectory }));
                _activeUpdateInstaller = installer;
                RefreshWindowsInstallerStatus();
            }
            // A committed update may close this app. If the old app survives,
            // report the launched process result, not a claim about the running version or rollback.
            var completion = await installer.ObserveExitAsync(WindowsInstallActivity.WaitForExitAsync,
                process => process.ExitCode, lifetime);
            if (!_closed && !_shuttingDown && !lifetime.IsCancellationRequested && completion.FeedbackKey is { } notice)
            {
                _lastExactInstallerExit = notice;
                Toast(L.T(notice), completion.IsWarning ? MessageKind.Warning : MessageKind.Info);
            }
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (UpdateDownloadCanceledException)
        { if (!_closed) Toast(L.T("已取消下载")); }
        catch (System.ComponentModel.Win32Exception e) when (e.NativeErrorCode == 1223 && !installer.HasAcquiredProcess)
        { if (!_closed) Toast(UpdateText("已取消安装","Installation canceled")); }
        catch (Exception)
        {
            // Background outages are silent; a click always gets actionable feedback without sensitive details.
            if ((manual || directory is not null) && !_closed)
            {
                var state = installer.RecheckExit(WindowsInstallActivity.ReadProcess);
                Toast(state == InstallerProcessState.Running ? L.T(UpdateInstallerExit.RunningKey) :
                    installer.RequiresReopen ? L.T(UpdateInstallerExit.UnconfirmedKey) :
                    UpdateText("更新未完成，请稍后重试","Update not completed. Try again later."), MessageKind.Warning);
            }
        }
        finally
        {
            // Keep the exact handle and stage when observation failed or when
            // another maintenance operation may still be active. A later check
            // can safely recover an exited owner, without guessing by name/PID.
            try
            {
                var retain = installer.RequiresReopen || (installer.HasAcquiredProcess &&
                    WindowsInstallActivity.ReadMaintenance() != MachineMaintenanceState.Idle);
                if (retain && directory is not null && !_closed && !_shuttingDown && !lifetime.IsCancellationRequested)
                    _pendingUpdateInstaller = new(installer, directory);
                else
                {
                    ReleaseInstallerHandle(installer);
                    if (!retain && directory is not null && installer.MayRemoveStage) RemoveUpdateDownload(directory);
                }
            }
            finally
            {
                if (ReferenceEquals(_activeUpdateInstaller, installer)) _activeUpdateInstaller = null;
                _updateInFlight = false;
                if (!_closed)
                {
                    ManualWindowsUpdateButton.IsEnabled = true;
                    RefreshWindowsInstallerStatus();
                }
            }
        }
    }

    private bool InstallerAvailable(bool notify)
    {
        var pending = _pendingUpdateInstaller;
        if (pending is not null)
        {
            var state = pending.Handoff.RecheckExit(WindowsInstallActivity.ReadProcess);
            if (state != InstallerProcessState.Exited)
            {
                RefreshWindowsInstallerStatus();
                if (notify) Toast(L.T(state == InstallerProcessState.Running
                    ? UpdateInstallerExit.RunningKey : UpdateInstallerExit.UnconfirmedKey), MessageKind.Warning);
                return false;
            }
        }
        var maintenance = WindowsInstallActivity.ReadMaintenance();
        if (maintenance != MachineMaintenanceState.Idle)
        {
            RefreshWindowsInstallerStatus();
            if (notify) Toast(L.T(maintenance == MachineMaintenanceState.Active
                ? UpdateInstallerExit.MaintenanceKey : UpdateInstallerExit.MaintenanceUnknownKey), MessageKind.Warning);
            return false;
        }
        if (pending is not null)
        {
            // Both predicates are required: the exact process exited and
            // maintenance no longer owns the machine lock.
            _pendingUpdateInstaller = null;
            ReleaseInstallerHandle(pending.Handoff);
            RemoveUpdateDownload(pending.Directory);
            RefreshWindowsInstallerStatus();
        }
        return true;
    }

    private bool InstallerRequiresWindowExit()
    {
        // The tray preference remains unchanged. Only a user-approved
        // staged launch with an actual acquired process can temporarily
        // turn a close request into normal shutdown for maintenance.
        var owner = _activeUpdateInstaller ?? _pendingUpdateInstaller?.Handoff;
        return owner is { HasAcquiredProcess: true } &&
            owner.InspectProcess(WindowsInstallActivity.ReadProcess) == InstallerProcessState.Running;
    }

    private static void ReleaseInstallerHandle(UpdateInstallerHandoff<Process> installer)
    {
        try { installer.ReleaseHandle(); } // release only our handle; never terminate Setup
        catch (Exception error) { Debug.WriteLine("Installer process handle release failed: " + error.GetType().Name); }
    }

    private void RetireUpdateInstaller()
    {
        if (_pendingUpdateInstaller is not { } pending) return;
        _pendingUpdateInstaller = null;
        ReleaseInstallerHandle(pending.Handoff); // never delete an uncertain stage on shutdown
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
