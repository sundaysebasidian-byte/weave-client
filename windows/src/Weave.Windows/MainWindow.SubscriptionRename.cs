using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Weave.Windows.Core;

namespace Weave.Windows;

public sealed partial class MainWindow
{
    private bool _subscriptionRenameOpen;

    private async void RenameSubscription_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _closed || _shuttingDown || _subscriptionRenameOpen || _subscriptionEditDialogOpen || !_dataLoaded ||
            _page != "1" || RejectUnavailableLibrary()) return;
        if (SubscriptionListView.SelectedItems.Count != 1 ||
            SubscriptionListView.SelectedItems[0] is not SubscriptionRecord record)
        {
            Toast(L.T("重命名时请只选择一份订阅。"), MessageKind.Info);
            return;
        }
        if (!ProfileDisplayRename.CanRename(record))
        {
            Toast(L.T(ProfileDisplayRename.LegacyIdentity), MessageKind.Warning);
            return;
        }
        var oldName = record.Name;
        await RunCancellableAsync(async token =>
        {
            if (_closed || _shuttingDown || RejectUnavailableLibrary()) return;
            if (!_model.IsCurrentProfileReference(record) || record.Name != oldName)
            {
                Toast(L.T("订阅在预览期间已变化，请重新读取"), MessageKind.Warning);
                return;
            }
            _subscriptionRenameOpen = true;
            try
            {
                var name = await ShowSubscriptionRenameAsync(record, oldName, token);
                token.ThrowIfCancellationRequested();
                if (name is null || _closed || _shuttingDown) return;
                ProfileDisplayRenameReceipt receipt;
                try { receipt = await _model.RenameDisplayNameAsync(record, oldName, name, token); }
                catch (ProfileEditPhaseFailure error) when (error.Phase == ProfileEditPhase.Persistence)
                {
                    _failedRetries.BlockUntilReopen();
                    throw;
                }
                // A confirmed atomic rename is acknowledged even if Escape was
                // pressed during the write. Do not re-fetch or reset old evidence.
                if (_closed || _shuttingDown) return;
                if (receipt.Presentation != ArchivePresentation.Published)
                {
                    _failedRetries.BlockUntilReopen();
                    Toast(L.T("名称已保存，但列表未完整刷新。请退出并重新打开 Weave，无需再次保存。"), MessageKind.Warning);
                    return;
                }
                if (!receipt.Changed)
                {
                    Toast(L.T("订阅名称未改变。"), MessageKind.Info);
                    return;
                }
                try
                {
                    _routeLabels?.RefreshProfileLabels();
                    RefreshRouteSubscriptions();
                    RefreshServices();
                    ApplySubscriptionSearch();
                    UpdateListHeights();
                    UpdateDashboard(); // saved selection only; applied session remains its captured snapshot
                }
                catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException)
                {
                    Toast(L.T("名称已保存，但部分显示信息未刷新，无需再次保存。"), MessageKind.Warning);
                    return;
                }
                Toast(L.T("已保存显示名称。订阅内容及现有连接未改变。"), MessageKind.Success);
            }
            finally { _subscriptionRenameOpen = false; }
        });
    }

    private async Task<string?> ShowSubscriptionRenameAsync(SubscriptionRecord record, string oldName, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (RootGrid.XamlRoot is null) return null;
        var name = new TextBox { Header = L.T("名称"), Text = oldName };
        var explanation = new TextBlock
        {
            Text = L.T("仅修改本地显示名称，不访问服务商，不改节点或连接。"),
            TextWrapping = TextWrapping.Wrap,
        };
        var validation = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetLiveSetting(validation, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(explanation); panel.Children.Add(name); panel.Children.Add(validation);
        var dialog = new ContentDialog
        {
            Title = L.T("重命名订阅"), XamlRoot = RootGrid.XamlRoot, RequestedTheme = RootGrid.ActualTheme,
            Content = panel, PrimaryButtonText = L.T("保存名称"), CloseButtonText = L.T("取消"),
            DefaultButton = ContentDialogButton.Close,
        };
        string? accepted = null;
        bool closing = false;
        void TryHide()
        {
            if (closing) return;
            try { dialog.Hide(); }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        }
        dialog.PrimaryButtonClick += (dialogSender, args) =>
        {
            accepted = null;
            if (_closed || _shuttingDown || token.IsCancellationRequested)
            { args.Cancel = true; TryHide(); return; }
            if (!_model.IsCurrentProfileReference(record) || record.Name != oldName || !_model.LibraryViewUsable)
            {
                args.Cancel = true;
                validation.Text = L.T("订阅在预览期间已变化，请重新读取");
                validation.Visibility = Visibility.Visible;
                return;
            }
            if (!ProfileDisplayRename.TryNormalize(name.Text, out var normalized))
            {
                args.Cancel = true;
                validation.Text = L.T(ProfileDisplayRename.InvalidName);
                validation.Visibility = Visibility.Visible;
                name.Focus(FocusState.Programmatic);
                return;
            }
            accepted = normalized;
        };
        dialog.Opened += (dialogSender, args) =>
        {
            if (token.IsCancellationRequested || _closed || _shuttingDown) TryHide();
            else { name.Focus(FocusState.Programmatic); name.SelectAll(); }
        };
        dialog.Closing += (dialogSender, args) => closing = true;
        using var registration = token.Register(() =>
        {
            try { DispatcherQueue.TryEnqueue(TryHide); }
            catch (Exception error) when (error is InvalidOperationException or System.Runtime.InteropServices.COMException) { }
        });
        try
        {
            token.ThrowIfCancellationRequested();
            var result = await dialog.ShowAsync();
            token.ThrowIfCancellationRequested();
            return result == ContentDialogResult.Primary && !_closed && !_shuttingDown ? accepted : null;
        }
        finally { closing = true; }
    }
}
