using Weave.Windows.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Web.WebView2.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _privacyOpen;
    private ContentDialog? _activePrivacyDialog;
    private PrivacySessionLease? _activePrivacyLease;

    private bool PrivacyModelEligible() => !_closed && !_shuttingDown &&
        PrivacySessionLease.Eligible(_model.ActiveConnection, _model.IsConnected, _model.IsPreviewSession);
    private long PrivacyRevision() => _model.NetworkRevision;
    private ConnectionEndpoint? PrivacyEndpoint() => _model.ActiveConnection;

    private bool OwnsPrivacyDialog(PrivacySessionLease lease, ContentDialog? dialog) =>
        dialog is not null && ReferenceEquals(_activePrivacyLease, lease) && ReferenceEquals(_activePrivacyDialog, dialog);

    private void HideOwnedPrivacyDialog(PrivacySessionLease lease, ContentDialog? dialog)
    {
        if (!OwnsPrivacyDialog(lease, dialog)) return;
        try { dialog!.Hide(); }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        { System.Diagnostics.Debug.WriteLine("Privacy dialog close unavailable: " + error.GetType().Name); }
    }

    // A queued old model notification must not close a fresh consent panel.
    // Compare the actual current identity to this exact lease before hiding.
    private void RetirePrivacyIfChanged()
    {
        if (_activePrivacyLease is not { } lease) return;
        if (lease.IsRetired || !lease.CheckCurrent(PrivacyRevision, PrivacyEndpoint, PrivacyModelEligible))
            HideOwnedPrivacyDialog(lease, _activePrivacyDialog);
    }

    private void RetirePrivacyForShutdown()
    {
        if (_activePrivacyLease is not { } lease) return;
        lease.Retire();
        HideOwnedPrivacyDialog(lease, _activePrivacyDialog);
    }

    private async void BrowserPrivacy_Click(object sender, RoutedEventArgs e) => await OpenPrivacyAsync(false);
    private async void DnsPrivacy_Click(object sender, RoutedEventArgs e) => await OpenPrivacyAsync(true);
    private async Task OpenPrivacyAsync(bool dns)
    {
        if (_closed || _shuttingDown || _privacyOpen || _summaryOpen || _proxySnapshotOpen || _busy) return;
        if (_model.ActiveConnection is not { } bundle || !PrivacySessionLease.Eligible(bundle, _model.IsConnected, _model.IsPreviewSession))
        { MessageText.Text = L.T("请先连接代理"); return; }
        _privacyOpen = true;
        using var lease = new PrivacySessionLease(bundle, _model.NetworkRevision, _lifetime.Token);
        _activePrivacyLease = lease;
        try { await RunPrivacySessionAsync(dns, bundle, lease); }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
        {
            if (!_closed && lease.CheckCurrent(PrivacyRevision, PrivacyEndpoint, PrivacyModelEligible))
                MessageText.Text = L.T("请先关闭当前面板，再查看连接");
        }
        finally
        {
            lease.Retire();
            if (ReferenceEquals(_activePrivacyLease, lease))
            {
                _privacyOpen = false;
                _activePrivacyDialog = null;
                _activePrivacyLease = null;
            }
        }
    }

    private async Task RunPrivacySessionAsync(bool dns, ConnectionEndpoint bundle, PrivacySessionLease lease)
    {
        var consent = new ContentDialog
        {
            Title = dns ? L.T("打开 DNS 出口实测？") : L.T("开始浏览器隐私实验？"),
            Content = dns ? L.T("将在隔离的内置浏览器中访问 browserleaks.com/dns。该第三方会看到测试流量和出口地址；结果属于此浏览器，不代表其他应用。")
                : L.T("HTTPS 出口查询会访问 ipify；WebRTC 将向 Google / Cloudflare 的 STUN 服务发包，可能显露直连公网地址。指纹特征仅在本机计算，不上传。检测只代表内置浏览器，不替代你常用浏览器的实测。"),
            PrimaryButtonText = L.T("允许本次检测"), CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
        };
        _activePrivacyDialog = consent;
        var granted = await consent.ShowAsync() == ContentDialogResult.Primary;
        if (!lease.AcceptConsent(granted, OwnsPrivacyDialog(lease, consent), PrivacyRevision, PrivacyEndpoint, PrivacyModelEligible)) return;

        var directory = Path.Combine(AppPaths.DataRoot, "privacy-sessions", Guid.NewGuid().ToString("N"));
        WebView2? web = null;
        ContentDialog? dialog = null;
        Task<ContentDialogResult>? display = null;
        var loaded = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var opened = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        bool stopRequested = false, retirementQueued = false;
        bool RequireLiveBrowser()
        {
            var current = lease.RequireActive(OwnsPrivacyDialog(lease, dialog) &&
                opened.Task.IsCompletedSuccessfully && display is { IsCompleted: false },
                PrivacyRevision, PrivacyEndpoint, PrivacyModelEligible);
            if (!current && lease.IsRetired && !retirementQueued &&
                OwnsPrivacyDialog(lease, dialog) && display is { IsCompleted: false })
            {
                // The navigation callback may be first to discover retirement.
                // Cancel that navigation synchronously; do not reenter native
                // dialog/WebView close from inside the navigation callback.
                retirementQueued = true;
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (lease.IsRetired && OwnsPrivacyDialog(lease, dialog))
                    {
                        StopOwnedBrowser();
                        HideOwnedPrivacyDialog(lease, dialog);
                    }
                });
            }
            return current;
        }
        void StopOwnedBrowser()
        {
            if (stopRequested || web is null) return;
            try
            {
                if (web.CoreWebView2 is not { } core) return;
                stopRequested = true;
                core.Stop(); // best effort; Close and owned-profile cleanup remain mandatory below
            }
            catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException)
            { System.Diagnostics.Debug.WriteLine("Privacy browser stop unavailable: " + error.GetType().Name); }
        }

        try
        {
            web = new WebView2 { Width = Math.Max(420, Math.Min(940, RootGrid.ActualWidth - 120)), Height = Math.Max(320, Math.Min(620, RootGrid.ActualHeight - 150)) };
            web.Loaded += (_, _) => loaded.TrySetResult();
            dialog = new ContentDialog { Title = dns ? L.T("DNS 出口 · 第三方实测") : L.T("浏览器隐私 · 本机实验"),
                Content = web, CloseButtonText = L.T("关闭并清理"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
            dialog.Resources["ContentDialogMaxWidth"] = 1100d;
            _activePrivacyDialog = dialog;
            dialog.Opened += (_, _) => opened.TrySetResult();
            dialog.Closing += (_, _) =>
            {
                if (!OwnsPrivacyDialog(lease, dialog)) return;
                lease.Retire();
                StopOwnedBrowser();
            };
            display = dialog.ShowAsync().AsTask();
            await Task.WhenAll(loaded.Task, opened.Task).WaitAsync(TimeSpan.FromSeconds(10), lease.Token);
            if (!RequireLiveBrowser()) return;

            var environment = await CoreWebView2Environment.CreateWithOptionsAsync(null, directory, new CoreWebView2EnvironmentOptions
            {
                AdditionalBrowserArguments = $"--proxy-server=http://127.0.0.1:{bundle.MixedPort} --proxy-bypass-list=<-loopback> --disable-background-networking --disable-sync --no-first-run",
            });
            if (!RequireLiveBrowser()) return;
            await web.EnsureCoreWebView2Async(environment);
            if (!RequireLiveBrowser()) return;
            var core = web.CoreWebView2;
            core.Settings.IsWebMessageEnabled = false;
            core.Settings.AreDevToolsEnabled = false;
            core.Settings.AreDefaultContextMenusEnabled = false;
            core.Settings.IsPasswordAutosaveEnabled = false;
            core.Settings.IsGeneralAutofillEnabled = false;
            core.NewWindowRequested += (_, args) => args.Handled = true;
            core.DownloadStarting += (_, args) => args.Cancel = true;
            core.PermissionRequested += (_, args) => args.State = CoreWebView2PermissionState.Deny;
            core.ProcessFailed += (_, args) =>
            {
                if (args.ProcessFailedKind is CoreWebView2ProcessFailedKind.BrowserProcessExited or CoreWebView2ProcessFailedKind.RenderProcessExited)
                {
                    if (!RequireLiveBrowser()) return;
                    MessageText.Text = L.T("浏览器检测已中断，未作安全结论；请重新检测");
                    lease.Retire();
                    StopOwnedBrowser();
                    HideOwnedPrivacyDialog(lease, dialog);
                }
            };
            core.NavigationStarting += (_, args) =>
            {
                if (!PrivacySessionLease.AllowsNavigation(RequireLiveBrowser(), dns, args.Uri))
                    args.Cancel = true;
            };

            if (dns)
            {
                if (!RequireLiveBrowser()) return;
                core.Navigate("https://browserleaks.com/dns");
            }
            else
            {
                // The bundled HTML starts the consented HTTPS/STUN tests.
                // Never submit it after a close or changed network during its asynchronous read.
                if (!await lease.NavigateTemplateAsync(
                    token => File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "Assets", "privacy-lab.html"), token),
                    template => PrivacyLabText.Localize(template, L.Language), RequireLiveBrowser, html => web.NavigateToString(html)))
                    return;
            }
            await display;
            await core.Profile.ClearBrowsingDataAsync();
        }
        catch (OperationCanceledException) when (lease.Token.IsCancellationRequested) { }
        catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException or IOException or UnauthorizedAccessException or TimeoutException or OperationCanceledException)
        {
            if (lease.IsActive && !_closed && (display is null || !display.IsCompleted) &&
                ReferenceEquals(_activePrivacyLease, lease) && lease.CheckCurrent(PrivacyRevision, PrivacyEndpoint, PrivacyModelEligible))
                MessageText.Text = L.T("浏览器实验无法打开；请检查 Microsoft Edge WebView2 Runtime 是否安装。未自动安装或下载组件。");
        }
        finally
        {
            lease.Retire();
            StopOwnedBrowser();
            HideOwnedPrivacyDialog(lease, dialog);
            try { web?.Close(); }
            catch (Exception error) when (error is System.Runtime.InteropServices.COMException or InvalidOperationException) { }
            // WebView2 may keep files locked briefly after Close. Retry only this session's
            // generated directory, never the user's browser profile or global cookies.
            foreach (var delay in new[] { 0, 250, 750, 1500 })
            {
                if (delay > 0) await Task.Delay(delay);
                try { if (Directory.Exists(directory)) Directory.Delete(directory, true); break; }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException)
                {
                    if (delay == 1500 && !_closed && ReferenceEquals(_activePrivacyLease, lease))
                        MessageText.Text = L.T("浏览器已关闭，但部分临时文件仍被系统占用");
                }
            }
        }
    }
}
