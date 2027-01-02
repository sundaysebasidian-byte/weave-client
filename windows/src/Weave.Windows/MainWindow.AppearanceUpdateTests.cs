using System.Diagnostics;
using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    // Only the disposable hosted, explicit isolated interaction capture.
    // The normal UI and update feed have no test override.
    private async Task CheckAppearanceAndUpdateRecoveryAsync(string capture)
    {
        if (Environment.GetEnvironmentVariable("WEAVE_APPEARANCE_UPDATE_SELF_TEST") != "1") return;
        if (Environment.GetEnvironmentVariable("GITHUB_ACTIONS") != "true" ||
            string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("WEAVE_DATA_ROOT")) ||
            Environment.GetEnvironmentVariable("WEAVE_UI_SELF_TEST") != "1")
            throw new InvalidOperationException("Appearance/update proof requires a disposable hosted capture.");

        static void Require(bool value, string check)
        {
            if (!value) throw new InvalidOperationException(check);
        }

        var originalPage = _page;
        NavigateTo("3");
        RootGrid.UpdateLayout();
        var original = _appearance;
        Require(original.Theme == 0 && original.Mode == AppearanceMode.Light && !_appearanceDark &&
            _appearanceWriter is null, "Exact initial minimal light QA preference.");
        var entered = new TaskCompletionSource<int>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var release = new ManualResetEventSlim();
        var writeCount = 0;
        var errors = new List<long>();
        var uiThread = Environment.CurrentManagedThreadId;
        var saved = new AppearancePreferenceWriter(setting =>
        {
            if (Interlocked.Increment(ref writeCount) == 1)
            {
                entered.TrySetResult(Environment.CurrentManagedThreadId);
                if (!release.Wait(TimeSpan.FromSeconds(30))) throw new IOException("QA disk gate deadline");
            }
            AtomicFile.WriteAllBytes(_themePath, System.Text.Encoding.UTF8.GetBytes(setting.Serialize()));
        }, errors.Add);
        _appearanceWriter = saved;
        var themeSteps = new List<object>();
        async Task AssertTheme(bool dark, string label, double elapsedMs)
        {
            RootGrid.UpdateLayout();
            await Task.Delay(80);
            Require(_appearanceDark == dark && _appearance.Theme == 0 &&
                _appearance.Mode == (dark ? AppearanceMode.Dark : AppearanceMode.Light) &&
                RootGrid.RequestedTheme == (dark ? ElementTheme.Dark : ElementTheme.Light) &&
                RootGrid.ActualTheme == (dark ? ElementTheme.Dark : ElementTheme.Light) &&
                ModeSelector.SelectedIndex == (int)_appearance.Mode &&
                ThemeToggleButton.IsChecked == dark &&
                ((SolidColorBrush)ThemeBrush("WeaveCanvasBrush")).Color.Equals(Rgb(CurrentColors.Base)),
                "Actual theme, glyph-independent palette and mode must follow the last accepted interaction.");
            themeSteps.Add(new { label, dark, elapsedMs, mode = _appearance.Mode.ToString(), phase = RootGrid.ActualTheme.ToString() });
        }

        try
        {
            await CaptureAppearanceFrameAsync(capture + ".theme-before.png");
            var clock = Stopwatch.StartNew();
            ThemeToggleButton.IsChecked = !(_appearanceDark);
            var firstMs = clock.Elapsed.TotalMilliseconds;
            var writerThread = await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            Require(writerThread != uiThread && !release.IsSet, "Durable write truly blocked off the UI thread.");
            await AssertTheme(true, "first-dark", firstMs);
            await CaptureAppearanceFrameAsync(capture + ".theme-dark.png");
            clock.Restart();
            ThemeToggleButton.IsChecked = !(_appearanceDark);
            await AssertTheme(false, "second-light", clock.Elapsed.TotalMilliseconds);
            await CaptureAppearanceFrameAsync(capture + ".theme-light.png");
            // Latest final choice is light and must be saved, even though the
            // active dark write remains intentionally blocked.
            Require(!release.IsSet && writeCount == 1, "Both user-visible changes preceded the first durable completion.");
            release.Set();
            await saved.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(20));
            Require(writeCount == 2 && errors.Count == 0 &&
                AppearanceSetting.Parse(File.ReadAllText(_themePath)) == original, "Latest light persisted after blocked dark.");
            File.WriteAllText(capture + ".theme-recovery.json", JsonSerializer.Serialize(new
            {
                scope = "real WinUI theme handler and actual render with controlled blocked durable write; external native UI Automation follows",
                uiThread, writerThread, writes = writeCount, final = File.ReadAllText(_themePath),
                steps = themeSteps, originalTheme = original.Theme, activeProxy = _model.IsConnected,
                palette = Hex(((SolidColorBrush)ThemeBrush("WeaveCanvasBrush")).Color)
            }));
        }
        finally
        {
            release.Set();
            await saved.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(20));
            _appearanceWriter = null;
            _appearance = original;
            ApplyAppearance(false);
        }
        // Reproduce the actual signed paired native failure: light selected and
        // rendered while a SAME FileShare.ReadWrite | Delete reader owns the old dark file.
        // On Windows, atomic overwrite may still fail with native ACCESS_DENIED.
        var darkSaved = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var shareFault = new TaskCompletionSource<(int HResult, string Type)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var sharedAttempts = 0;
        var sharedFailures = new List<long>();
        var shareWriter = new AppearancePreferenceWriter(setting =>
        {
            Interlocked.Increment(ref sharedAttempts);
            try
            {
                AtomicFile.WriteAllBytes(_themePath, System.Text.Encoding.UTF8.GetBytes(setting.Serialize()));
                if (setting.Mode == AppearanceMode.Dark) darkSaved.TrySetResult(true);
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                if (setting.Mode == AppearanceMode.Light)
                    shareFault.TrySetResult((error.HResult, error.GetType().Name));
                throw;
            }
        }, sharedFailures.Add);
        _appearanceWriter = shareWriter;
        FileStream? readerLease = null;
        try
        {
            ThemeToggleButton.IsChecked = true;
            await darkSaved.Task.WaitAsync(TimeSpan.FromSeconds(5));
            await AssertTheme(true, "shared-reader-initial-dark", 0);
            readerLease = new FileStream(_themePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            var retryClock = Stopwatch.StartNew();
            ThemeToggleButton.IsChecked = false;
            var fault = await shareFault.Task.WaitAsync(TimeSpan.FromSeconds(5));
            Require(fault.HResult is unchecked((int)0x80070005) or unchecked((int)0x80070020) or unchecked((int)0x80070021),
                "Actual Windows transient atomic-replacement error under the same read share.");
            // Release the actual short reader as soon as its native fault
            // and real selected/rendered theme are observed; do not spend the
            // retry budget on a test screenshot or additional animation wait.
            RootGrid.UpdateLayout();
            Require(!_appearanceDark && _appearance.Mode == AppearanceMode.Light &&
                RootGrid.RequestedTheme == ElementTheme.Light && RootGrid.ActualTheme == ElementTheme.Light &&
                ThemeToggleButton.IsChecked == false && ModeSelector.SelectedIndex == (int)AppearanceMode.Light,
                "Actual visible light was applied before the held dark file could be replaced.");
            string retained;
            using (var reader = new StreamReader(readerLease, leaveOpen: true)) retained = reader.ReadToEnd();
            Require(AppearanceSetting.Parse(retained).Mode == AppearanceMode.Dark,
                "The held reader still owns the complete previous dark bytes after visible light.");
            readerLease.Dispose();
            readerLease = null;
            await shareWriter.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(5));
            var final = File.ReadAllText(_themePath);
            Require(AppearanceSetting.Parse(final) == original && sharedAttempts >= 3 && sharedFailures.Count == 0,
                "Actual latest light retried and persisted after exact reader retirement without another UI input.");
            File.WriteAllText(capture + ".theme-retry.json", JsonSerializer.Serialize(new
            {
                scope = "actual WinUI dark-to-light with real same-share read handle, exact native replacement fault, latest retry",
                fault.HResult, exceptionType = fault.Type, share = "ReadWrite, Delete", retained,
                visibleModeBeforeRelease = _appearance.Mode.ToString(), themeBeforeRelease = RootGrid.ActualTheme.ToString(),
                attempts = sharedAttempts, failures = sharedFailures.Count, final, elapsedMs = retryClock.Elapsed.TotalMilliseconds
            }));
        }
        finally
        {
            readerLease?.Dispose();
            await shareWriter.CloseAndDrainAsync().WaitAsync(TimeSpan.FromSeconds(5));
            _appearanceWriter = null;
            _appearance = original;
            ApplyAppearance(false);
        }
        NavigateTo(originalPage);
        RootGrid.UpdateLayout();

        // Reproduce failed wait state using an actual owned child and retained
        // kernel handle. The staged marker is not an executable and is never
        // launched. No feed/network, elevation or real installation is used.
        Require(WindowsInstallActivity.ReadMaintenance() == MachineMaintenanceState.Idle &&
            _pendingUpdateInstaller is null && _activeUpdateInstaller is null &&
            !InstallerRequiresWindowExit(), "No pre-existing maintenance or pending update.");
        var dir = Path.Combine(UpdateCache, Guid.NewGuid().ToString("N"));
        var marker = Path.Combine(dir, "Weave-Setup.exe");
        using (UpdateFiles.PinDirectories(dir, create: true))
            File.WriteAllText(marker, "synthetic stage marker only");
        var name = @"Local\WeaveUpdateUiTest-" + Guid.NewGuid().ToString("N");
        using var exit = new EventWaitHandle(false, EventResetMode.ManualReset, name);
        var shell = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe");
        var args = new ProcessStartInfo(shell) { UseShellExecute = false, CreateNoWindow = true };
        foreach (var arg in new[] { "-NoProfile", "-NonInteractive", "-Command",
            "$h=[Threading.EventWaitHandle]::OpenExisting('" + name + "');try{if(!$h.WaitOne(30000)){exit 7}}finally{$h.Dispose()};exit 0" })
            args.ArgumentList.Add(arg);
        var owner = new UpdateInstallerHandoff<Process>();
        var child = Process.Start(args) ?? throw new InvalidOperationException("Owned update observation child not launched.");
        owner.Launch(() => child);
        var pid = child.Id;
        bool released = false, processExited = false, blockedLive = false, blockedMachine = false, cleared = false;
        bool activeInspectable = false, retainedInspectable = false, machineInspectable = false,
            restartBlocked = false, unknownInspectable = false, idleNoClaim = false;
        bool InspectAs(string key)
        {
            InspectWindowsInstaller_Click(InspectWindowsInstallerButton, new RoutedEventArgs());
            return InspectWindowsInstallerButton.IsEnabled && WindowsInstallerStatusText.Visibility == Visibility.Visible &&
                WindowsInstallerStatusText.Text == L.T(key);
        }
        try
        {
            _activeUpdateInstaller = owner;
            _updateInFlight = true;
            ManualWindowsUpdateButton.IsEnabled = false;
            try
            {
                activeInspectable = InspectAs(UpdateInstallerExit.RunningKey) &&
                    !ManualWindowsUpdateButton.IsEnabled && File.Exists(marker) && !owner.ExitObserved && !child.HasExited;
                Require(activeInspectable, "Read-only status remains accessible while update action is disabled.");
            }
            finally
            {
                _activeUpdateInstaller = null;
                _updateInFlight = false;
                ManualWindowsUpdateButton.IsEnabled = true;
            }
            try
            {
                await owner.ObserveExitAsync((_, _) => Task.FromException(new IOException("Controlled wait observation failure")), _ => 0, CancellationToken.None);
                throw new InvalidOperationException("Expected controlled wait failure.");
            }
            catch (IOException) { }
            _pendingUpdateInstaller = new(owner, dir);
            retainedInspectable = InspectAs(UpdateInstallerExit.RunningKey) &&
                _pendingUpdateInstaller?.Handoff == owner && File.Exists(marker) && !owner.ExitObserved;
            Require(retainedInspectable, "Read-only inspection must not reconcile or delete a retained stage.");
            await CheckWindowsUpdatesAsync(manual: true);
            blockedLive = MessageText.Text == L.T(UpdateInstallerExit.RunningKey) &&
                _pendingUpdateInstaller?.Handoff == owner && File.Exists(marker) && InstallerRequiresWindowExit();
            Require(blockedLive, "Actual manual update did not distinguish live retained owner.");
            exit.Set();
            using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
            await WindowsInstallActivity.WaitForExitAsync(child, deadline.Token);
            processExited = child.Id == pid && child.ExitCode == 0 &&
                WindowsInstallActivity.ReadProcess(child) == InstallerProcessState.Exited;
            Require(processExited, "Exact owned update witness exited normally.");
            // Only on this disposable hosted runner, assert the same named
            // existence lock that the actual setup/uninstaller creates.
            using (var maintenance = new Mutex(false, WindowsInstallActivity.MaintenanceMutex, out var created))
            {
                Require(created, "No foreign maintenance lock may be used by QA.");
                await CheckWindowsUpdatesAsync(manual: true);
                blockedMachine = MessageText.Text == L.T(UpdateInstallerExit.MaintenanceKey) &&
                    _pendingUpdateInstaller?.Handoff == owner && owner.ExitObserved && File.Exists(marker);
                Require(blockedMachine, "Actual exited owner cannot clear live machine maintenance.");
                machineInspectable = InspectAs(UpdateInstallerExit.MaintenanceKey) && File.Exists(marker) &&
                    _pendingUpdateInstaller?.Handoff == owner;
                Require(machineInspectable, "Exited launcher must not mask live machine installation.");
                var savedPending = _pendingUpdateInstaller;
                _pendingUpdateInstaller = null; // restart-like loss of the exact handle, not actual setup
                try
                {
                    restartBlocked = InspectAs(UpdateInstallerExit.MaintenanceKey) &&
                        !InstallerAvailable(notify: false) && File.Exists(marker);
                    Require(restartBlocked, "Machine lock must remain visible and block another launch without the prior handle.");
                }
                finally { _pendingUpdateInstaller = savedPending; }
            }
            cleared = InstallerAvailable(notify: true);
            released = _pendingUpdateInstaller is null;
            Require(cleared && released && !Directory.Exists(dir) && !InstallerRequiresWindowExit() &&
                WindowsInstallActivity.ReadMaintenance() == MachineMaintenanceState.Idle,
                "Closed owner plus released maintenance lock must allow another update without restart.");
            idleNoClaim = InspectAs(UpdateInstallerInspection.IdleKey);
            Require(idleNoClaim, "Idle after cleanup cannot claim the current version or completed installation.");
            var unidentified = new UpdateInstallerHandoff<Process>();
            try { unidentified.Launch(() => null); }
            catch (IOException) { }
            _activeUpdateInstaller = unidentified;
            try
            {
                unknownInspectable = InspectAs(UpdateInstallerExit.UnconfirmedKey) && unidentified.RequiresReopen;
                Require(unknownInspectable, "Unidentified launch must remain unconfirmed.");
            }
            finally
            {
                _activeUpdateInstaller = null;
                unidentified.ReleaseHandle();
                RefreshWindowsInstallerStatus();
            }
            File.WriteAllText(capture + ".update-recovery.json", JsonSerializer.Serialize(new
            {
                scope = "actual owned Windows process and machine mutex, controlled wait failure, manual update entry and stage cleanup; not actual installation",
                pid, blockedLive, processExited, blockedMachine, cleared, released, stageRemoved = !Directory.Exists(dir),
                activeInspectable, retainedInspectable, machineInspectable, restartBlocked, unknownInspectable, idleNoClaim,
                ordinaryTrayUnchanged = _closeToTray, installerRequiresExitAfter = InstallerRequiresWindowExit()
            }));
            MessageClose_Click(this, new RoutedEventArgs());
        }
        finally
        {
            exit.Set();
            if (!released)
            {
                if (!child.WaitForExit(20000)) { child.Kill(); child.WaitForExit(10000); }
                RetireUpdateInstaller();
                owner.ReleaseHandle(); // idempotent; only our exact test handle
            }
        }
    }

    private async Task CaptureAppearanceFrameAsync(string path)
    {
        var picture = new Microsoft.UI.Xaml.Media.Imaging.RenderTargetBitmap();
        await picture.RenderAsync(RootGrid, (int)RootGrid.ActualWidth, (int)RootGrid.ActualHeight);
        var buffer = await picture.GetPixelsAsync();
        using var reader = global::Windows.Storage.Streams.DataReader.FromBuffer(buffer);
        var pixels = new byte[buffer.Length]; reader.ReadBytes(pixels);
        var folder = await global::Windows.Storage.StorageFolder.GetFolderFromPathAsync(Path.GetDirectoryName(path)!);
        var file = await folder.CreateFileAsync(Path.GetFileName(path), global::Windows.Storage.CreationCollisionOption.FailIfExists);
        using var stream = await file.OpenAsync(global::Windows.Storage.FileAccessMode.ReadWrite);
        var encoder = await global::Windows.Graphics.Imaging.BitmapEncoder.CreateAsync(global::Windows.Graphics.Imaging.BitmapEncoder.PngEncoderId, stream);
        encoder.SetPixelData(global::Windows.Graphics.Imaging.BitmapPixelFormat.Bgra8,
            global::Windows.Graphics.Imaging.BitmapAlphaMode.Premultiplied, (uint)picture.PixelWidth, (uint)picture.PixelHeight, 96, 96, pixels);
        await encoder.FlushAsync();
    }
}
