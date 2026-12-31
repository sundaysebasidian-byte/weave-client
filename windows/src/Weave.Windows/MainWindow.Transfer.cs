using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;
using WinRT.Interop;
using System.Runtime.InteropServices.WindowsRuntime;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private readonly ShareOwnership<OneTimeLanTransferServer> _shareOwner = new();
    private Task _shareCleanup = Task.CompletedTask;
    private Task? _shareStartTask;
    private CancellationTokenSource? _shareStartupCancellation;
    private readonly LanReceivePreviewState _receiveDraft = new();
    private (object Owner, CancellationTokenSource Cancellation)? _receiveOperation;
    private bool _settingReceiveFields, _receiveDiscardNotice;
    private readonly CameraScanSlot _cameraScan = new();
    private bool _requireLanAddressChoice, _updatingLanAddresses, _lanAddressReadFailed;
    private sealed class StaleLanShareAddressException : InvalidOperationException { }
    private int _shareCount;
    private readonly LanTransferPublication<OneTimeLanTransferServer> _sharePublication = new();
    private bool SharePublished => _sharePublication.Current is not null;
    private const string ShareAddressRetired = "旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。";
    private const string ShareCloseUnconfirmed = "旧链接已撤销，但通道关闭尚未确认。";
    private string _shareStatusKey = "尚未开始分享";
    private const string ShareFinished = "分享通道已关闭（已传送、超时或连接中断）。如接收未完成，请重新生成。";

    private void ClearSharePresentation(string status)
    {
        _sharePublication.Clear();
        CopyShareLinkButton.IsEnabled = false;
        _shareCount = 0;
        _shareStatusKey = status;
        ShareQr.Source = null; ShareQr.Visibility = Visibility.Collapsed;
        ShareLink.Text = ""; ShareCode.Text = ""; ShareCode.Visibility = Visibility.Collapsed;
        ShareStatus.Text = L.T(status);
        UpdateShareSurface();
    }

    private void RefreshShareLanguage()
    {
        if (_sharePublication.Current is { } published && _shareOwner.IsOwner(published.Revision, published.Owner) && !published.Owner.Completion.IsCompleted)
        {
            ShareCode.Text = L.T("两端核对码  ") + published.Owner.Link.ConfirmationCode();
            ShareStatus.Text = SharingStatus(_shareCount, published.Address.Address);
        }
        else ShareStatus.Text = L.T(SharePublished ? ShareFinished : _shareStatusKey);
        UpdateLanAddressHint();
    }

    private static string SharingStatus(int count, string host) =>
        L.F($"正在分享 {count} 份订阅 · 5 分钟有效 · 接收一次即关闭") +
        "\n" + L.T("当前分享地址") + " " + host;

    private void OpenShareAddressPanel()
    {
        NavigateTo("5");
        SendSection.StartBringIntoView();
    }

    private string LanAddressFeedback() => _lanAddressReadFailed ? L.T("无法读取网络接口") :
        (LanAddress.Items.Count == 0 ? L.T("没有可用的局域网 IPv4 地址，请连接与手机相同的 Wi-Fi、热点或 USB 网络。") :
            L.T("请选择连接手机的 Wi-Fi、热点或 USB 网络地址"));

    private void UpdateLanAddressHint()
    {
        if (LanAddressHint is null) return;
        var show = _lanAddressReadFailed || LanAddress.SelectedItem is not LanTransferAddressChoice;
        LanAddressHint.Text = show ? LanAddressFeedback() : "";
        LanAddressHint.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
    }

    // Once an explicit read observes an invalid/unknown old owner, revoke the
    // publication and copyable UI synchronously, before awaiting owned cleanup.
    private bool RetireObservedInvalidShare(IReadOnlyList<LanTransferAddressChoice>? choices)
    {
        var snapshot = _sharePublication.Current;
        if (snapshot is null) return false;
        var retired = _sharePublication.RetireInvalid(_shareOwner, snapshot, choices, snapshot.Owner.Completion.IsCompleted);
        if (retired is not { } invalid) return false;
        _requireLanAddressChoice = true; // no auto-selection after a stale/unknown publication
        try
        {
            ClearSharePresentation(ShareAddressRetired);
            if (!_closed)
            {
                MessageText.Text = L.T(ShareAddressRetired);
                Toast(MessageText.Text, MessageKind.Warning);
            }
        }
        finally
        {
            // A synchronous failed retirement must publish its warning AFTER the
            // revocation feedback. Cancellation is still tracked even if UI fails.
            var cleanup = QueueShareRetirement(invalid.Retired);
            _ = ObserveAddressRetirementAsync(invalid.Revision, cleanup);
        }
        return true;
    }

    private async Task ObserveAddressRetirementAsync(ulong revision, Task cleanup)
    {
        try
        {
            await cleanup;
            if (ReferenceEquals(_shareCleanup, cleanup) && cleanup.IsCompletedSuccessfully)
                _shareCleanup = Task.CompletedTask;
        }
        // A failed close remains tracked until an explicit transition awaits it.
        // Otherwise a synchronously failed observer could allow the next start
        // in the same dispatcher action to bypass the failed cleanup.
        catch (Exception)
        {
            if (!_closed && _shareOwner.IsCurrent(revision))
            {
                ClearSharePresentation(ShareCloseUnconfirmed);
                MessageText.Text = L.T(ShareCloseUnconfirmed);
                Toast(MessageText.Text, MessageKind.Warning);
            }
        }
    }

    private LanTransferAddressChoice? RefreshLanAddressChoices() => RefreshLanAddressChoices(out _);

    private LanTransferAddressChoice? RefreshLanAddressChoices(out bool revoked)
    {
        revoked = false;
        var previous = LanAddress.SelectedItem as LanTransferAddressChoice;
        _updatingLanAddresses = true;
        try
        {
            IReadOnlyList<LanTransferAddressChoice>? choices;
            try { choices = OneTimeLanTransferServer.LocalAddressChoices(); }
            // Scope the fallback strictly to the actual NIC observation. Unknown
            // provider failures cannot crash a synchronous UI action or leave
            // an old owner actionable; do not catch UI/ownership errors here.
            catch (Exception) { choices = null; }
            revoked = RetireObservedInvalidShare(choices);
            if (choices is null)
            {
                _requireLanAddressChoice |= previous is not null;
                _lanAddressReadFailed = true;
                LanAddress.ItemsSource = Array.Empty<LanTransferAddressChoice>();
                LanAddress.SelectedItem = null;
                LanAddress.SelectedIndex = -1;
                return null;
            }
            var decision = LanTransferAddressCatalog.Reconcile(choices, previous, _requireLanAddressChoice);
            _lanAddressReadFailed = false;
            _requireLanAddressChoice = decision.RequireExplicitChoice;
            LanAddress.ItemsSource = choices;
            LanAddress.SelectedItem = decision.Selected;
            if (decision.Selected is null) LanAddress.SelectedIndex = -1;
            return decision.Selected;
        }
        finally
        {
            _updatingLanAddresses = false;
            UpdateLanAddressHint();
        }
    }

    private void LanAddress_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_updatingLanAddresses) return;
        if (LanAddress.SelectedItem is LanTransferAddressChoice) _requireLanAddressChoice = false;
        UpdateLanAddressHint();
    }

    // Opening the page merely reads interface identities; no listener starts.
    private void PrepareTransferPage()
    {
        if (_closed || _busy || !_initialized) return;
        RefreshLanAddressChoices();
        if (ShareSubscriptions.SelectedItems.Count == 0 && SubscriptionComboBox.SelectedItem is SubscriptionRecord current && ShareSubscriptions.Items.Contains(current))
            ShareSubscriptions.SelectedItems.Add(current);
    }

    // Sharing from the library menu shows the same choice on the sync page.
    private void MirrorShareSelection(SubscriptionRecord[] selected)
    {
        ShareSubscriptions.SelectedItems.Clear();
        foreach (var record in selected)
            if (ShareSubscriptions.Items.Contains(record)) ShareSubscriptions.SelectedItems.Add(record);
    }

    private void UpdateShareSurface()
    {
        var link = ShareLink.Text.Length > 0;
        ShareArea.Visibility = link || _shareStatusKey != "尚未开始分享" ? Visibility.Visible : Visibility.Collapsed;
        ShareLink.Visibility = CopyShareLinkButton.Visibility = link ? Visibility.Visible : Visibility.Collapsed;
        ShareLinkArea.Visibility = link || _shareStatusKey == "正在准备分享…" ? Visibility.Visible : Visibility.Collapsed;
    }

    private static void RequireCurrentShareAddress(LanTransferAddressChoice choice)
    {
        try
        {
            if (LanTransferAddressCatalog.Find(OneTimeLanTransferServer.LocalAddressChoices(), choice) is null)
                throw new StaleLanShareAddressException();
        }
        catch (System.Net.NetworkInformation.NetworkInformationException)
        {
            throw new StaleLanShareAddressException();
        }
    }

    // Detach happens on the UI dispatcher before any await. Only the detached owner is retired.
    // Keep every outstanding retirement available to Stop/Shutdown, including natural completion.
    private Task QueueShareRetirement(OneTimeLanTransferServer? server)
    {
        if (server is null) return _shareCleanup;
        var disposal = server.DisposeAsync().AsTask();
        return _shareCleanup = _shareCleanup.IsCompletedSuccessfully ? disposal : Task.WhenAll(_shareCleanup, disposal);
    }

    private async Task AwaitShareRetirementAsync(Task cleanup)
    {
        try { await cleanup; }
        finally
        {
            if (ReferenceEquals(_shareCleanup, cleanup) && cleanup.IsCompleted) _shareCleanup = Task.CompletedTask;
        }
    }

    private async void ShareLan_Click(object sender, RoutedEventArgs e)
    {
        if (RejectUnavailableLibrary()) return;
        var selected = (_page == "5" ? ShareSubscriptions : SubscriptionListView).SelectedItems.Cast<SubscriptionRecord>().ToArray();
        if (_page != "5") MirrorShareSelection(selected);
        if (selected.Length == 0)
        {
            MessageText.Text = L.T("先在订阅列表勾选要同步的订阅");
            Toast(MessageText.Text, MessageKind.Warning);
            return;
        }
        await RunActionAsync(async () =>
        {
            // The picker can hold an address from an earlier network. Always
            // reconcile current local owners before creating a server.
            var choice = RefreshLanAddressChoices(out var revoked);
            OpenShareAddressPanel();
            if (choice is null)
            {
                if (!revoked)
                {
                    MessageText.Text = LanAddressFeedback();
                    Toast(MessageText.Text, MessageKind.Warning);
                }
                return;
            }
            // A synchronous close failure must not start a new listener in
            // this same action. Keep its specific warning and tracked error.
            if (revoked && _shareCleanup.IsCompleted && !_shareCleanup.IsCompletedSuccessfully) return;
            var items = selected.Select(record => new TransferSubscription(record.Name, record.Source, record.ProviderYaml)).ToArray();
            var (revision, retired) = _shareOwner.Advance();
            ClearSharePresentation("正在准备分享…");
            LanAddress.IsEnabled = ShareAddressRefreshButton.IsEnabled = false;
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
            _shareStartupCancellation = cancellation;
            var start = StartOwnedShareAsync(revision, choice, items, QueueShareRetirement(retired), cancellation.Token);
            _shareStartTask = start;
            try { await start; }
            finally
            {
                if (ReferenceEquals(_shareStartTask, start)) _shareStartTask = null;
                if (ReferenceEquals(_shareStartupCancellation, cancellation)) _shareStartupCancellation = null;
                if (!_closed) LanAddress.IsEnabled = ShareAddressRefreshButton.IsEnabled = true;
            }
        });
    }

    private async Task StartOwnedShareAsync(ulong revision, LanTransferAddressChoice choice, TransferSubscription[] items, Task prior, CancellationToken token)
    {
        OneTimeLanTransferServer? server = null;
        try
        {
            await AwaitShareRetirementAsync(prior);
            if (_closed || !_shareOwner.IsCurrent(revision)) return;
            token.ThrowIfCancellationRequested();
            server = await Task.Run(() =>
            {
                RequireCurrentShareAddress(choice);
                token.ThrowIfCancellationRequested();
                return new OneTimeLanTransferServer(choice.Address, items);
            }, token);
            // Constructor/QR may finish after Stop or Close. Never publish a stale owner's link.
            if (_closed || token.IsCancellationRequested || !_shareOwner.TryOwn(revision, server))
            {
                await server.DisposeAsync();
                return;
            }
            var link = server.Link.Encode();
            var code = server.Link.ConfirmationCode();
            _ = ObserveTransferAsync(revision, server);
            var image = await QrTransfer.RenderAsync(link);
            if (_closed || token.IsCancellationRequested || !_shareOwner.IsOwner(revision, server) || server.Completion.IsCompleted) return;

            // The interface could have changed while generating the QR. Never
            // publish an invitation to a different or now-ambiguous address owner.
            RequireCurrentShareAddress(choice);
            // All active presentation fields are published together, only after rendering succeeds.
            if (!_sharePublication.TryPublish(_shareOwner, revision, server, choice))
                throw new InvalidOperationException(L.T(ShareFinished));
            _shareCount = items.Length;
            ShareLink.Text = link;
            ShareCode.Text = L.T("两端核对码  ") + code; ShareCode.Visibility = Visibility.Visible;
            ShareQr.Source = image; ShareQr.Visibility = Visibility.Visible;
            ShareStatus.Text = SharingStatus(items.Length, server.Link.Host);
            CopyShareLinkButton.IsEnabled = true;
            UpdateShareSurface();
            OpenShareAddressPanel();
        }
        catch (Exception error)
        {
            if (server is not null && _shareOwner.ReleaseIfOwned(revision, server))
                await AwaitShareRetirementAsync(QueueShareRetirement(server));
            // A revoked action cannot overwrite the current generation's feedback.
            if (_closed || token.IsCancellationRequested || !_shareOwner.IsCurrent(revision)) return;
            if (server is null && prior.IsCompleted && !prior.IsCompletedSuccessfully)
            {
                // A failed retired owner is not a successful predecessor.
                // No new server was constructed; explain the unconfirmed close.
                ClearSharePresentation(ShareCloseUnconfirmed);
                MessageText.Text = L.T(ShareCloseUnconfirmed);
                Toast(MessageText.Text, MessageKind.Warning);
                return;
            }
            if (error is StaleLanShareAddressException)
            {
                // An observed stale owner must be explicitly chosen again even
                // if the next enumeration happens to return one address.
                _requireLanAddressChoice = true;
                LanAddress.SelectedItem = null;
                RefreshLanAddressChoices();
                ClearSharePresentation("所选网络地址已改变，请重新选择后再分享。");
                OpenShareAddressPanel();
                MessageText.Text = L.T("所选网络地址已改变，请重新选择后再分享。");
                Toast(MessageText.Text, MessageKind.Warning);
                return;
            }
            ClearSharePresentation(ShareFinished);
            throw;
        }
    }

    private async Task ObserveTransferAsync(ulong revision, OneTimeLanTransferServer server)
    {
        try { await server.Completion; }
        catch (Exception) { /* The listener is closed in the server's finally; retire its key below. */ }
        if (!_shareOwner.ReleaseIfOwned(revision, server)) return;
        if (!_closed) ClearSharePresentation(ShareFinished);
        try { await AwaitShareRetirementAsync(QueueShareRetirement(server)); }
        catch (Exception) { if (!_closed && _shareOwner.IsCurrent(revision)) MessageText.Text = L.T("分享已关闭"); }
    }

    private async Task StopShareAsync()
    {
        var (revision, retired) = _shareOwner.Advance();
        ClearSharePresentation("正在停止分享…");
        var pending = _shareStartTask ?? Task.CompletedTask;
        var cleanup = AwaitShareRetirementAsync(QueueShareRetirement(retired));
        var stopped = false;
        try
        {
            try { _shareStartupCancellation?.Cancel(); }
            finally { await Task.WhenAll(pending, cleanup); }
            stopped = true;
        }
        finally
        {
            if (_shareOwner.IsCurrent(revision)) ClearSharePresentation(stopped ? "分享已停止" : ShareCloseUnconfirmed);
        }
    }

    private async void StopShare_Click(object sender, RoutedEventArgs e)
    {
        try { await StopShareAsync(); }
        catch
        {
            if (!_closed && _shareStatusKey == ShareCloseUnconfirmed)
                MessageText.Text = L.T(ShareCloseUnconfirmed);
        }
    }
    private void RefreshAddresses_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed) return;
        if (RefreshLanAddressChoices(out var revoked) is null && !revoked) MessageText.Text = LanAddressFeedback();
    }
    private void CopyShareLink_Click(object sender, RoutedEventArgs e)
    {
        var published = _sharePublication.Current;
        if (published is null || !_shareOwner.IsOwner(published.Revision, published.Owner) ||
            published.Owner.Completion.IsCompleted || ShareLink.Text.Length == 0)
        { Toast(L.T("请先开始分享，再复制一次性链接。"), MessageKind.Warning); return; }
        // Copy is a deliberate action too: observe the current interface owner
        // before copying an invitation. No background listener or polling added.
        RefreshLanAddressChoices();
        if (!ReferenceEquals(_sharePublication.Current, published) || !_shareOwner.IsOwner(published.Revision, published.Owner) ||
            published.Owner.Completion.IsCompleted || ShareLink.Text.Length == 0) return;
        CopyText(ShareLink.Text, L.T("已复制一次性链接，已请求禁用剪贴板历史和跨设备漫游；不要发到公开群聊"));
    }
    // TextChanging is synchronous (including non-user text updates). It
    // changes authority only; do not update the visual tree inside it.
    private void ReceiveLink_TextChanging(TextBox sender, TextBoxTextChangingEventArgs e)
    {
        if (!_initialized || _closed || _settingReceiveFields) return;
        _receiveDiscardNotice |= _receiveDraft.LinkChanged();
    }

    private void ReceiveCode_TextChanging(TextBox sender, TextBoxTextChangingEventArgs e)
    {
        if (!_initialized || _closed || _settingReceiveFields) return;
        _receiveDiscardNotice |= _receiveDraft.CodeChanged();
    }

    private void ReceiveDraft_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!_initialized || _closed) return;
        UpdateCodeBoxes();
        if (!_settingReceiveFields) SynchronizeReceiveDraft();
    }

    private void SetReceiveFields(string link, string code)
    {
        _settingReceiveFields = true;
        try { ReceiveLink.Text = link; ReceiveCode.Text = code; }
        finally { _settingReceiveFields = false; }
        UpdateCodeBoxes();
    }

    private void ReceiveCode_FocusChanged(object sender, RoutedEventArgs e) => UpdateCodeBoxes();

    // The field itself is transparent; its digits are shown one to a box, with the next one outlined while typing.
    private void UpdateCodeBoxes()
    {
        var code = ReceiveCode.Text;
        var current = ReceiveCode.FocusState == FocusState.Unfocused ? -1 : Math.Min(code.Length, 5);
        var digits = new[] { CodeDigit0, CodeDigit1, CodeDigit2, CodeDigit3, CodeDigit4, CodeDigit5 };
        for (var i = 0; i < digits.Length; i++)
        {
            digits[i].Text = i < code.Length ? code[i].ToString() : "";
            ((Border)digits[i].Parent).BorderBrush = i == current ? ThemeBrush("WeaveAccentBrush") : null;
        }
    }

    private void ClearReceivePreviewVisuals()
    {
        ReceiveConfirmArea.Visibility = Visibility.Collapsed;
        ReceivePreview.ItemsSource = null;
        ConfirmTransferButton.IsEnabled = false;
    }

    private void SynchronizeReceiveDraft()
    {
        if (_closed || !_initialized) return;
        if (_receiveDraft.TakeCodeClear()) SetReceiveFields(ReceiveLink.Text, "");
        if (_receiveOperation is { } operation && !_receiveDraft.Owns(operation.Owner) &&
            !operation.Cancellation.IsCancellationRequested)
        {
            // Only cancel receive work owned by the obsolete invitation/offer.
            // The authority has already been retired even if a callback fails.
            try { operation.Cancellation.Cancel(); } catch (AggregateException) { }
        }
        if (_receiveDraft.Current is null) ClearReceivePreviewVisuals();
        if (_receiveDiscardNotice)
        {
            _receiveDiscardNotice = false;
            Toast(L.T("接收邀请已更改，旧预览已丢弃。请重新核对后接收。"), MessageKind.Warning);
        }
        UpdateReceiveActions();
    }

    private void UpdateReceiveActions()
    {
        if (!_initialized || _closed) return;
        var ready = _dataLoaded && _model.LibraryViewUsable && !_busy;
        ReceiveButton.IsEnabled = ready && LanReceivePreviewState.CanSubmit(ReceiveLink.Text, ReceiveCode.Text);
        ReceivePreview.IsEnabled = ready && _receiveDraft.Current is not null;
        ConfirmTransferButton.IsEnabled = ready && ReceiveConfirmArea.Visibility == Visibility.Visible && _receiveDraft.Current is { } offer &&
            _receiveDraft.TrySelect(offer, ReceivePreview.SelectedItems.Cast<TransferSubscription>(), out _);
        DiscardReceivePreviewButton.IsEnabled = ready && _receiveDraft.Current is not null;
    }

    private void ReceivePreview_SelectionChanged(object sender, SelectionChangedEventArgs e) => UpdateReceiveActions();

    private void InstallReceiveInvitation(string value)
    {
        _receiveDraft.Retire();
        _receiveDraft.TakeCodeClear();
        _receiveDiscardNotice = false;
        SetReceiveFields(value, ""); // every validated scan requires its own code
        SynchronizeReceiveDraft();
    }

    private void DiscardReceivePreview_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _busy || _receiveDraft.Current is null) return;
        _receiveDraft.Retire();
        SynchronizeReceiveDraft();
        Toast(L.T("已丢弃接收预览，未导入订阅。"), MessageKind.Info);
    }

    private async void ReceiveLan_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || RejectUnavailableLibrary()) return;
        if (!_dataLoaded) { MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。"); return; }
        SynchronizeReceiveDraft();
        if (!LanReceivePreviewState.CanSubmit(ReceiveLink.Text, ReceiveCode.Text))
        { Toast(L.T("请粘贴有效互传链接，并填写发送设备显示的六位核对码。"), MessageKind.Warning); return; }

        await RunCancellableAsync(async token =>
        {
            SynchronizeReceiveDraft();
            var raw = ReceiveLink.Text;
            var code = ReceiveCode.Text;
            if (!LanReceivePreviewState.CanSubmit(raw, code)) return;
            var ticket = _receiveDraft.Begin();
            ClearReceivePreviewVisuals();
            UpdateReceiveActions();
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token);
            _receiveOperation = (ticket, cancellation);
            LanTransferLink? link = null;
            var attempted = false;
            try
            {
                link = LanTransferLink.Parse(raw);
                if (code != link.ConfirmationCode())
                {
                    SetReceiveFields(raw, "");
                    throw new InvalidDataException(L.T("请填写发送设备显示的六位核对码"));
                }
                cancellation.Token.ThrowIfCancellationRequested();
                attempted = true;
                IReadOnlyList<TransferSubscription> received;
                try { received = await LanTransferClient.FetchAsync(link, cancellation.Token); }
                catch (Exception error) when (!_receiveDraft.Owns(ticket) &&
                    error is OperationCanceledException or HttpRequestException or IOException or TimeoutException)
                { return; } // an old request must not overwrite a new invitation's feedback

                if (_closed || !_receiveDraft.Owns(ticket)) return;
                cancellation.Token.ThrowIfCancellationRequested();
                SetReceiveFields("", ""); // discard the secret only for this exact invitation
                var offer = _receiveDraft.TryPublish(ticket, received, cancellation.Token);
                if (offer is null) return;
                try
                {
                    ReceivePreview.ItemsSource = offer.Items;
                    ReceivePreview.SelectAll();
                    ReceiveConfirmArea.Visibility = Visibility.Visible;
                    MessageText.Text = L.T("已解密，尚未写入。请确认勾选要导入的订阅；同源订阅会更新，不删除其他订阅。");
                }
                catch
                {
                    // If the UI never fully presented this offer, it cannot
                    // authorize importing unseen contents.
                    _receiveDraft.RetireOwner(offer);
                    throw;
                }
            }
            finally
            {
                if (link is not null) System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key);
                if (_receiveOperation is { } operation && ReferenceEquals(operation.Owner, ticket)) _receiveOperation = null;
                if (_receiveDraft.RetireOwner(ticket) && attempted && !_closed) SetReceiveFields("", "");
                if (!_closed) SynchronizeReceiveDraft();
            }
        });
    }

    private async void ConfirmTransfer_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || RejectUnavailableLibrary()) return;
        if (!_dataLoaded) { MessageText.Text = L.T("本地规则尚未成功读取。请在分流页重试读取后再保存或连接。"); return; }
        SynchronizeReceiveDraft();
        if (ReceiveConfirmArea.Visibility != Visibility.Visible || _receiveDraft.Current is not { } offer ||
            !_receiveDraft.TrySelect(offer, ReceivePreview.SelectedItems.Cast<TransferSubscription>(), out var selected))
        { MessageText.Text = L.T("请先接收并选择订阅"); return; }
        await RunCancellableAsync(async token =>
        {
            SynchronizeReceiveDraft();
            if (!_receiveDraft.TrySelect(offer, selected, out var approved)) return;
            using var cancellation = CancellationTokenSource.CreateLinkedTokenSource(token);
            _receiveOperation = (offer, cancellation);
            try
            {
                ArchiveImportOutcome outcome;
                try { outcome = await _model.ImportTransferAsync(approved, cancellation.Token); }
                catch (OperationCanceledException) when (!_receiveDraft.Owns(offer) && cancellation.IsCancellationRequested)
                { return; }
                // An acknowledged write is not canceled by a newer form edit.
                // Do not clear any newer invitation and do not offer it twice.
                _receiveDraft.RetireOwner(offer);
                if (!_closed)
                {
                    if (outcome.Presentation == ArchivePresentation.LibraryReopenRequired)
                        Toast(L.F($"已同步 {outcome.CommittedAdds} 份订阅。列表未完整刷新，请退出并重新打开 Weave。"), MessageKind.Error);
                    else
                        Toast(L.F($"已安全同步 {outcome.CommittedAdds} 份订阅；未选中的内容未导入。重新连接后应用新配置。"), MessageKind.Success);
                }
            }
            finally
            {
                if (_receiveOperation is { } operation && ReferenceEquals(operation.Owner, offer)) _receiveOperation = null;
                if (!_closed) SynchronizeReceiveDraft();
            }
        });
    }

    private async void QrFile_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _shuttingDown || _busy || RejectUnavailableLibrary()) return;
        await RunCancellableAsync(token => ReadOwnedQrImageAsync(
            () => DesktopFilePicker.Open(WindowNative.GetWindowHandle(this), L.T("二维码图片\0*.png;*.jpg;*.jpeg;*.bmp;*.webp\0\0")), token));
    }

    // Both file-dialog and QR-image drop use the same ephemeral intent. A
    // decoded QR must not replace a newer draft or navigate a retired visit.
    // Observe edits synchronously without retaining any link/code contents.
    private async Task ReadOwnedQrImageAsync(Func<string?> selectPath, CancellationToken token)
    {
        var page = _page;
        var visit = _pageVisits.Current;
        if (page is not ("1" or "5")) return;
        bool retired = false;
        bool StillOwned() => !retired && !_closed && !_shuttingDown && !_hiddenToTray && !_minimized &&
            _dataLoaded && _model.LibraryViewUsable && _page == page && _pageVisits.IsCurrent(visit);
        if (!StillOwned()) return;

        void DraftChanging(TextBox sender, TextBoxTextChangingEventArgs args) => retired = true;
        // Closing the import form retires the read; the sync page's card is always open.
        DependencyObject originPanel = page == "1" ? ImportPanel : ReceiveSection;
        long? panelWatch = null;
        string? value = null;
        try
        {
            ReceiveLink.TextChanging += DraftChanging;
            ReceiveCode.TextChanging += DraftChanging;
            SubscriptionUrlBox.TextChanging += DraftChanging;
            panelWatch = originPanel.RegisterPropertyChangedCallback(UIElement.VisibilityProperty, (_, _) => retired = true);
            token.ThrowIfCancellationRequested();
            var path = selectPath();
            if (path is null || !StillOwned()) return;
            token.ThrowIfCancellationRequested();
            value = await QrTransfer.ReadAsync(path, token);
        }
        catch (Exception error) when (!StillOwned() && IsCameraFailure(error))
        {
            // A superseded read must not replace the newer intent's feedback.
            return;
        }
        finally
        {
            ReceiveLink.TextChanging -= DraftChanging;
            ReceiveCode.TextChanging -= DraftChanging;
            SubscriptionUrlBox.TextChanging -= DraftChanging;
            if (panelWatch is long watch) originPanel.UnregisterPropertyChangedCallback(UIElement.VisibilityProperty, watch);
        }
        if (value is null || !StillOwned()) return;
        token.ThrowIfCancellationRequested();
        AcceptQr(value);
    }
    private void AcceptLanInvitation(string value, bool scanned)
    {
        var link = LanTransferLink.Parse(value);
        System.Security.Cryptography.CryptographicOperations.ZeroMemory(link.Key);
        // A validated new invitation is a preview, never authorization from
        // the previous link, previous code, or older decrypted contents.
        InstallReceiveInvitation(value);
        NavigateTo("5");
        ReceiveSection.StartBringIntoView();
        MessageText.Text = L.T(scanned ? "已识别手机互传二维码，请核对发送端六位码再接收" :
            "已识别互传链接，请核对发送端六位码再接收");
    }

    private void AcceptQr(string value)
    {
        if (value.StartsWith("weave://", StringComparison.OrdinalIgnoreCase))
        {
            AcceptLanInvitation(value, scanned: true);
        }
        else if (Uri.TryCreate(value, UriKind.Absolute, out var uri) && uri.Scheme == "https")
        {
            NavigateTo("1"); SetImportOpen(true); SubscriptionUrlBox.Text = value;
            MessageText.Text = L.T("已识别订阅链接，请确认后点击导入");
        }
        else throw new InvalidDataException(L.T("二维码不是 HTTPS 订阅或 Weave 加密互传链接"));
    }

    private static bool IsCameraFailure(Exception error) =>
        error is UnauthorizedAccessException or System.Runtime.InteropServices.COMException or
            InvalidOperationException or InvalidDataException or IOException or ArgumentException or NotSupportedException or OperationCanceledException;

    private async void CameraQr_Click(object sender, RoutedEventArgs e)
    {
        if (_closed || _busy || RejectUnavailableLibrary()) return;
        if (_cameraScan.CleanupUnconfirmed)
        {
            Toast(L.T("摄像头关闭尚未确认，请退出并重新打开 Weave，或改用二维码图片 / 链接。"), MessageKind.Warning);
            return;
        }
        // Reserve synchronously before any native await. Shutdown can join
        // this exact owner even if camera startup hasn't happened yet.
        var owner = _cameraScan.TryBegin();
        if (owner is null) return;
        bool cleanupConfirmed = false;
        try { cleanupConfirmed = await RunCameraScanAsync(owner); }
        catch (Exception error) when (IsCameraFailure(error))
        { if (!_closed) MessageText.Text = L.T("无法扫描：请检查 Windows 摄像头权限，或改用二维码图片 / 链接。"); }
        finally
        {
            if (!owner.IsFinished)
            {
                owner.Cancel();
                owner.CompleteAfterCleanup(false, false);
            }
            _cameraScan.End(owner, cleanupConfirmed);
        }
    }

    private async Task<bool> RunCameraScanAsync(CameraScanLease owner)
    {
        var windowLife = _lifetime.Token;
        using var captureLife = CancellationTokenSource.CreateLinkedTokenSource(windowLife);
        var captureToken = captureLife.Token;
        var preview = new Image { Width = 480, Height = 360 };
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(preview);
        panel.Children.Add(new TextBlock { Text = L.T("对准订阅或 Weave 互传二维码。图像只在本机识别，不保存、不上传。"), TextWrapping = TextWrapping.Wrap });
        var dialog = new ContentDialog { Title = L.T("扫描二维码"), Content = panel, CloseButtonText = L.T("取消"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme };
        var opened = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        Task<ContentDialogResult>? display = null;
        Task renderTask = Task.CompletedTask;
        int renderPending = 0;
        bool dialogOpened = false, displayClosed = false, cleanupConfirmed = true, scanFailed = false;
        Microsoft.UI.Xaml.Media.Imaging.WriteableBitmap? previewBitmap = null;
        CameraQrScanner? scanner = null;

        void CancelCapture()
        {
            try { captureLife.Cancel(); }
            catch (AggregateException error)
            { System.Diagnostics.Debug.WriteLine("Camera cancellation callback failed: " + error.GetType().Name); }
        }

        void HidePendingDialog()
        {
            if (!dialogOpened || display is not { IsCompleted: false }) return;
            try { dialog.Hide(); }
            catch (Exception error) when (IsCameraFailure(error))
            { System.Diagnostics.Debug.WriteLine("Camera dialog close unavailable: " + error.GetType().Name); }
        }

        dialog.Opened += (_, _) =>
        {
            dialogOpened = true;
            bool canOpen = !windowLife.IsCancellationRequested && owner.TryOpen();
            opened.TrySetResult(canOpen);
            if (!canOpen) HidePendingDialog();
        };
        dialog.Closing += (_, _) =>
        {
            owner.Closing();
            CancelCapture();
        };
        using var closeOnShutdown = windowLife.Register(() =>
        {
            // The logical result is retired before any queued UI work;
            // WinUI access itself remains on the modal dispatcher.
            owner.Cancel();
            DispatcherQueue.TryEnqueue(HidePendingDialog);
        });

        async Task RenderPreviewAsync(byte[] pixels, int width, int height)
        {
            try
            {
                if (_closed || !owner.CanCapture || captureToken.IsCancellationRequested) return;
                if (previewBitmap is null || previewBitmap.PixelWidth != width || previewBitmap.PixelHeight != height)
                    previewBitmap = new Microsoft.UI.Xaml.Media.Imaging.WriteableBitmap(width, height);
                var target = previewBitmap;
                using var stream = target.PixelBuffer.AsStream();
                await stream.WriteAsync(pixels, captureToken);
                // A queued frame or in-progress write can outlive dismissal.
                if (_closed || !owner.CanCapture || captureToken.IsCancellationRequested || !ReferenceEquals(target, previewBitmap)) return;
                target.Invalidate();
                preview.Source = target;
            }
            catch (Exception error) when (IsCameraFailure(error)) { }
            finally { Volatile.Write(ref renderPending, 0); }
        }
        void PreviewFrame(byte[] pixels, int width, int height)
        {
            if (!owner.CanCapture || Interlocked.Exchange(ref renderPending, 1) != 0) return;
            if (!DispatcherQueue.TryEnqueue(() =>
            {
                if (_closed || !owner.CanCapture || captureToken.IsCancellationRequested)
                { Volatile.Write(ref renderPending, 0); return; }
                renderTask = RenderPreviewAsync(pixels, width, height);
            })) Volatile.Write(ref renderPending, 0);
        }
        void FoundValue(string value)
        {
            DispatcherQueue.TryEnqueue(() =>
            {
                if (_closed || windowLife.IsCancellationRequested || !owner.TryAccept(value)) return;
                // Only an actually opened owner can accept. Hide directly
                // on its dispatcher; a user Closing event that ran first
                // permanently canceled this callback's ownership.
                try { dialog.Hide(); }
                catch (Exception error) when (IsCameraFailure(error))
                {
                    owner.Cancel();
                    CancelCapture();
                    scanFailed = true;
                }
            });
        }

        try
        {
            windowLife.ThrowIfCancellationRequested();
            display = dialog.ShowAsync().AsTask();
            var first = await Task.WhenAny(opened.Task, display).WaitAsync(windowLife);
            if (ReferenceEquals(first, opened.Task) && await opened.Task && !display.IsCompleted && owner.CanCapture)
            {
                // No camera request before the actual visible scan sheet.
                scanner = new CameraQrScanner();
                scanner.Preview += PreviewFrame;
                scanner.Found += FoundValue;
                try { await scanner.StartAsync(captureToken); }
                catch (OperationCanceledException) when (captureToken.IsCancellationRequested)
                {
                    // A valid first frame can close the sheet during native
                    // startup too; actual Closing arbitration decides.
                    if (windowLife.IsCancellationRequested) owner.Cancel();
                }
            }
            await display.WaitAsync(windowLife);
            displayClosed = true;
        }
        catch (OperationCanceledException) when (windowLife.IsCancellationRequested)
        { owner.Cancel(); }
        catch (Exception error) when (IsCameraFailure(error))
        {
            owner.Cancel();
            scanFailed = true;
        }
        finally
        {
            if (!displayClosed || _closed || windowLife.IsCancellationRequested) owner.Cancel();
            CancelCapture();
            // A native startup error must also close the scan modal; no
            // pending display task owns a QR after this cancellation.
            HidePendingDialog();
            if (scanner is not null)
            {
                scanner.Preview -= PreviewFrame;
                scanner.Found -= FoundValue;
                try { await scanner.DisposeAsync(); }
                catch (Exception error) when (IsCameraFailure(error))
                {
                    // Stop/disposal was attempted for every owned resource,
                    // but release is unconfirmed. Never open another camera
                    // in this process or accept this provisional result.
                    cleanupConfirmed = false;
                    owner.Cancel();
                }
            }
            // A frame write that had already started must settle before the
            // bitmap is released. Queued, not-started callbacks see retired
            // ownership and cannot create a new render task.
            await renderTask;
            try { preview.Source = null; }
            catch (Exception error) when (IsCameraFailure(error)) { }
            previewBitmap = null;
            // Only now may a lingering failed/canceled modal wait for its
            // UI close. No owned camera or in-flight frame remains active.
            if (display is { IsCompleted: false } unfinished && !windowLife.IsCancellationRequested)
            {
                try { await unfinished.WaitAsync(windowLife); }
                catch (Exception error) when (IsCameraFailure(error)) { owner.Cancel(); }
            }
        }

        var scanned = owner.CompleteAfterCleanup(cleanupConfirmed && displayClosed,
            !_closed && !windowLife.IsCancellationRequested && _cameraScan.IsOwner(owner) && _dataLoaded && _model.LibraryViewUsable);
        try
        {
            if (!_closed)
            {
                if (!cleanupConfirmed)
                    Toast(L.T("摄像头关闭尚未确认，请退出并重新打开 Weave，或改用二维码图片 / 链接。"), MessageKind.Warning);
                else if (scanFailed)
                    MessageText.Text = L.T("无法扫描：请检查 Windows 摄像头权限，或改用二维码图片 / 链接。");
                else if (scanned is not null)
                {
                    try { AcceptQr(scanned); }
                    catch (Exception error) when (IsCameraFailure(error))
                    { MessageText.Text = L.T("无法扫描：请检查 Windows 摄像头权限，或改用二维码图片 / 链接。"); }
                }
            }
        }
        catch (Exception error) when (IsCameraFailure(error))
        { System.Diagnostics.Debug.WriteLine("Camera completion UI unavailable: " + error.GetType().Name); }
        return cleanupConfirmed;
    }
}
